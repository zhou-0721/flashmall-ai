package com.flashmall.agent;

import com.flashmall.seckill.SeckillModels.SeckillItem;

import java.math.BigDecimal;
import java.util.List;

public final class AgentModels {
    private AgentModels() {}

    public record ChatRequest(String sessionId, String query) {}

    public record ParsedIntent(
            String intentType,
            String gender,
            String color,
            String category,
            BigDecimal budgetMax,
            String modelCode,
            List<String> keywords,
            boolean wantsOrder) {}

    public record CouponOption(
            long userCouponId,
            long couponId,
            String name,
            String type,
            String categoryScope,
            BigDecimal thresholdAmount,
            BigDecimal discountValue,
            boolean stackable) {}

    public record PricePlan(
            BigDecimal origPrice,
            BigDecimal seckillPrice,
            BigDecimal bestFinalPrice,
            BigDecimal savedAmount,
            List<String> appliedCoupons) {}

    public record RankedProduct(
            SeckillItem item,
            double score,
            String recallStrategy,
            int realtimeStock,
            PricePlan pricePlan) {}

    public record ChatTurnRecord(String role, String content, long latencyMs) {}

    public record AgentChatResponse(
            String sessionId,
            String traceId,
            String intentType,
            String recallStrategy,
            boolean guardrailTriggered,
            boolean requireOrderConfirmation,
            long parallelLatencyMs,
            String reply,
            List<RankedProduct> recommendations) {}

    public record AgentBenchmarkReport(
            String query,
            long serialLatencyMs,
            long parallelLatencyMs,
            double speedupPercent,
            int toolsExecuted) {}

    public record EvalCaseResult(
            String caseName,
            String query,
            boolean passed,
            String reason,
            long latencyMs) {}

    public record EvalReport(
            int totalCases,
            int passedCases,
            double passRatePercent,
            double injectionBlockRatePercent,
            List<EvalCaseResult> details) {}
}
