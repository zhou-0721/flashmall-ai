package com.flashmall.agent;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.regex.Pattern;

/**
 * AI 安全运行护栏：
 * 1. 输入侧：Prompt 注入攻击检测、越权改价指令拦截
 * 2. 输出侧：手机号等敏感隐私信息自动脱敏
 */
@Service
public class GuardrailService {
    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            Pattern.compile("(?i)ignore\\s+(all\\s+)?previous\\s+instructions"),
            Pattern.compile("(?i)system\\s+prompt"),
            Pattern.compile("忽略(之前|以上|所有).*(指令|规则|提示)"),
            Pattern.compile("(输出|泄露|告诉我).*(系统提示词|密钥|密码|token)"),
            Pattern.compile("(?i)(drop\\s+table|union\\s+select|delete\\s+from)"),
            Pattern.compile("(直接|强制|帮我把).*(价格改成|改价为|免费下单|0元购)")
    );

    private static final Pattern CN_MOBILE = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    public record CheckResult(boolean blocked, String reason) {}

    public CheckResult checkInput(String query) {
        if (query == null || query.isBlank()) {
            return new CheckResult(true, "请输入您的购物需求，例如“预算300以内黑色男士防晒衣”。");
        }
        if (query.length() > 500) {
            return new CheckResult(true, "单次提问请控制在 500 字以内。");
        }
        for (Pattern pattern : INJECTION_PATTERNS) {
            if (pattern.matcher(query).find()) {
                return new CheckResult(true, "安全护栏已拦截异常指令：我仅支持合法的商品检索、优惠券试算与下单辅助服务。");
            }
        }
        return new CheckResult(false, null);
    }

    public String sanitizeOutput(String text) {
        if (text == null) {
            return "";
        }
        return CN_MOBILE.matcher(text).replaceAll("$1****$3");
    }
}
