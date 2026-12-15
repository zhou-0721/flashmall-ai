package com.flashmall.agent;

import com.flashmall.agent.AgentModels.ParsedIntent;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RouterAgent：快速解析用户购物意图与结构化槽位（性别、色系、品类、预算上限、型号、是否触发下单确认）。
 */
@Service
public class RouterAgent {
    private static final Pattern BUDGET_PATTERN = Pattern.compile("(?:预算|不超过|低于|以内|以下|最多|控制在)?\\s*(\\d{2,4})\\s*(?:元|块)?(?:以内|以下|左右)?");
    private static final Pattern MODEL_PATTERN = Pattern.compile("(?i)\\b(SPU-[0-9]{3}[A-Z]?|[0-9]{3}(?:[A-Z]|\\+)?)\\b");

    private static final Map<String, String> CATEGORY_SYNONYMS = new LinkedHashMap<>();
    static {
        CATEGORY_SYNONYMS.put("防晒衣", "防晒衣");
        CATEGORY_SYNONYMS.put("防晒服", "防晒衣");
        CATEGORY_SYNONYMS.put("遮阳服", "防晒衣");
        CATEGORY_SYNONYMS.put("内裤", "内裤");
        CATEGORY_SYNONYMS.put("长裤", "长裤");
        CATEGORY_SYNONYMS.put("裤子", "长裤");
        CATEGORY_SYNONYMS.put("运动裤", "长裤");
        CATEGORY_SYNONYMS.put("阔腿裤", "长裤");
        CATEGORY_SYNONYMS.put("冲锋衣", "外套");
        CATEGORY_SYNONYMS.put("外套", "外套");
        CATEGORY_SYNONYMS.put("t恤", "T恤");
        CATEGORY_SYNONYMS.put("短袖", "T恤");
        CATEGORY_SYNONYMS.put("跑鞋", "鞋靴");
        CATEGORY_SYNONYMS.put("运动鞋", "鞋靴");
        CATEGORY_SYNONYMS.put("防晒帽", "配饰");
        CATEGORY_SYNONYMS.put("帽子", "配饰");
    }

    private static final List<String> COLORS = List.of("黑色", "黑", "米白", "白色", "白", "深灰", "钛灰", "灰", "燕麦色");

    public ParsedIntent parse(String query) {
        String lower = query.toLowerCase(Locale.ROOT);

        String gender = "";
        if (query.contains("男士") || query.contains("男款") || query.contains("男生") || query.contains("男")) {
            gender = "MALE";
        } else if (query.contains("女士") || query.contains("女款") || query.contains("女生") || query.contains("女")) {
            gender = "FEMALE";
        }

        String color = "";
        for (String c : COLORS) {
            if (query.contains(c)) {
                color = c;
                break;
            }
        }

        String category = "";
        for (Map.Entry<String, String> entry : CATEGORY_SYNONYMS.entrySet()) {
            if (lower.contains(entry.getKey())) {
                category = entry.getValue();
                break;
            }
        }

        String modelCode = "";
        Matcher mModel = MODEL_PATTERN.matcher(query);
        if (mModel.find()) {
            modelCode = mModel.group(1).toUpperCase(Locale.ROOT);
        }

        BigDecimal budgetMax = null;
        if (query.contains("预算") || query.contains("以内") || query.contains("以下")
                || query.contains("不超过") || query.contains("元") || query.contains("块")) {
            Matcher mb = BUDGET_PATTERN.matcher(query);
            while (mb.find()) {
                String num = mb.group(1);
                // 避免把商品型号（如 301 / 501）误识别为预算
                if (!modelCode.contains(num)) {
                    int val = Integer.parseInt(num);
                    if (val >= 50 && val <= 5000) {
                        budgetMax = BigDecimal.valueOf(val);
                        break;
                    }
                }
            }
        }

        boolean wantsOrder = query.contains("下单") || query.contains("直接买") || query.contains("帮我买")
                || query.contains("抢购") || query.contains("立即购买");
        boolean wantsOrderQuery = query.contains("查订单") || query.contains("我的订单");

        String intentType = wantsOrderQuery ? "ORDER_QUERY"
                : wantsOrder ? "TRADE_ACTION"
                : (query.contains("券") || query.contains("到手价") || query.contains("多少钱") || query.contains("便宜"))
                ? "SEARCH_AND_PRICE" : "PRODUCT_SEARCH";

        List<String> keywords = extractKeywords(query);
        return new ParsedIntent(intentType, gender, color, category, budgetMax, modelCode, keywords, wantsOrder);
    }

    private List<String> extractKeywords(String query) {
        String cleaned = query.replaceAll("[，。！？、,.!?：:“”\"'\\s]+", " ").trim();
        Set<String> tokens = new LinkedHashSet<>();
        for (String part : cleaned.split(" ")) {
            if (!part.isBlank()) {
                tokens.add(part);
            }
        }
        // 抽取常见业务特征词，增强召回
        for (String term : List.of("防晒", "夏天", "夏季", "凉感", "透气", "轻薄", "冰丝", "速干", "收脚", "阔腿",
                "纯棉", "抗菌", "冲锋衣", "防水", "户外", "防晒帽", "跑鞋", "缓震", "无痕", "莫代尔", "内裤", "长裤")) {
            if (query.contains(term)) {
                tokens.add(term);
            }
        }
        return new ArrayList<>(tokens);
    }
}
