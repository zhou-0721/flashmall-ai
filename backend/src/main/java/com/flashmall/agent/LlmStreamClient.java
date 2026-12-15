package com.flashmall.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashmall.agent.AgentModels.ParsedIntent;
import com.flashmall.agent.AgentModels.RankedProduct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

/**
 * 大模型流式客户端：
 * - 配置 flashmall.ai.api-key 时，直连 OpenAI 兼容协议 (DeepSeek / 通义千问 DashScope / OpenAI) 真实流式输出；
 * - 未配置 API Key 时，使用事实约束型本地流式合成器，严格基于检索与试算真实结果流式吐字（零幻觉、开箱即用）。
 */
@Service
public class LlmStreamClient {
    private static final Logger log = LoggerFactory.getLogger(LlmStreamClient.class);

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public LlmStreamClient(
            @Value("${flashmall.ai.api-key:}") String apiKey,
            @Value("${flashmall.ai.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl,
            @Value("${flashmall.ai.model:qwen-plus}") String model,
            ObjectMapper objectMapper) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    public String streamAnswer(
            String userQuery,
            ParsedIntent intent,
            String summary,
            String userPref,
            List<RankedProduct> products,
            Consumer<String> onDelta) {
        if (!apiKey.isBlank()) {
            try {
                return callRemoteOpenAiCompatible(userQuery, summary, userPref, products, onDelta);
            } catch (Exception e) {
                log.warn("Remote LLM call failed, falling back to grounded synthesizer: {}", e.getMessage());
            }
        }
        return streamGroundedFallback(userQuery, intent, products, onDelta);
    }

    private String callRemoteOpenAiCompatible(
            String userQuery, String summary, String userPref, List<RankedProduct> products, Consumer<String> onDelta)
            throws Exception {
        String systemPrompt = "你是 FlashMall AI 专业电商导购助手。严格依据提供的真实商品、实时库存和优惠券试算结果回答，严禁编造价格、库存或未提供的商品。回答简洁清晰，优先突出最优券后到手价与省钱金额。";
        StringBuilder context = new StringBuilder();
        context.append("用户偏好: ").append(userPref).append("\n");
        if (!summary.isBlank()) {
            context.append("历史摘要: ").append(summary).append("\n");
        }
        context.append("真实检索与算价结果:\n");
        for (int i = 0; i < products.size(); i++) {
            RankedProduct p = products.get(i);
            context.append(i + 1).append(". [").append(p.item().spuCode()).append("] ")
                    .append(p.item().title())
                    .append(" | 颜色:").append(p.item().color())
                    .append(" | 秒杀价:¥").append(p.pricePlan().seckillPrice())
                    .append(" | 最优到手价:¥").append(p.pricePlan().bestFinalPrice())
                    .append(" | 用券:").append(p.pricePlan().appliedCoupons())
                    .append(" | 实时库存:").append(p.realtimeStock()).append("件\n");
        }

        Map<String, Object> body = Map.of(
                "model", model,
                "stream", true,
                "temperature", 0.3,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", context + "\n用户提问: " + userQuery)));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();

        HttpResponse<java.io.InputStream> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() >= 300) {
            throw new IllegalStateException("LLM HTTP " + resp.statusCode());
        }

        StringBuilder full = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if ("[DONE]".equals(data) || data.isEmpty()) continue;
                JsonNode root = objectMapper.readTree(data);
                JsonNode delta = root.path("choices").path(0).path("delta").path("content");
                if (delta.isTextual()) {
                    String chunk = delta.asText();
                    full.append(chunk);
                    onDelta.accept(chunk);
                }
            }
        }
        return full.toString();
    }

    private String streamGroundedFallback(
            String userQuery, ParsedIntent intent, List<RankedProduct> products, Consumer<String> onDelta) {
        StringBuilder sb = new StringBuilder();
        if (products.isEmpty()) {
            sb.append("当前未检索到满足条件的在售商品，建议适当放宽颜色或预算筛选条件后再试。");
        } else {
            RankedProduct top = products.getFirst();
            sb.append("已为您并行完成 **混合检索 + 实时库存校验 + 最优优惠券试算**，首选推荐：\n\n");
            for (int i = 0; i < products.size(); i++) {
                RankedProduct p = products.get(i);
                sb.append(i + 1).append(". **").append(p.item().title()).append("**（款号 `")
                        .append(p.item().spuCode()).append("` · ").append(p.item().color()).append("）\n")
                        .append("   - 原价 ¥").append(p.pricePlan().origPrice())
                        .append(" → 秒杀价 ¥").append(p.pricePlan().seckillPrice())
                        .append(" → **最优到手价 ¥").append(p.pricePlan().bestFinalPrice()).append("**");
                if (!p.pricePlan().appliedCoupons().isEmpty()) {
                    sb.append("（自动叠加：").append(String.join(" + ", p.pricePlan().appliedCoupons()))
                            .append("，共省 ¥").append(p.pricePlan().savedAmount()).append("）");
                }
                sb.append("\n   - 实时可售库存：**").append(p.realtimeStock()).append(" 件** | 卖点：")
                        .append(p.item().description()).append("\n");
            }
            if (intent.wantsOrder()) {
                sb.append("\n检测到您有下单意向，为防止误操作，已为您生成 **「").append(top.item().title())
                        .append("」确认下单卡片**，请核对价格后点击下方按钮发起高并发秒杀下单。");
            } else {
                sb.append("\n如需直接抢购以上商品，可直接点击下方商品卡片的「一键秒杀」按钮，系统将走 Redis Lua + 异步队列为您极速锁库！");
            }
        }

        String text = sb.toString();
        if (onDelta != null) {
            // 按 6 字符分片流式推送，真实模拟 SSE 打字机效果
            int step = 6;
            for (int i = 0; i < text.length(); i += step) {
                onDelta.accept(text.substring(i, Math.min(text.length(), i + step)));
                try {
                    Thread.sleep(14);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return text;
    }
}
