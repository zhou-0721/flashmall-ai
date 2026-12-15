package com.flashmall.seckill;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public final class SeckillModels {
    private SeckillModels() {}

    public record SeckillItem(
            long id,
            String spuCode,
            String title,
            String brand,
            String category,
            String gender,
            String color,
            String sizeList,
            String tags,
            String description,
            BigDecimal origPrice,
            BigDecimal seckillPrice,
            int stock,
            int saleCount,
            LocalDateTime startTime,
            LocalDateTime endTime) {}

    public record SeckillOrder(
            @JsonFormat(shape = JsonFormat.Shape.STRING) long id,
            long userId,
            long itemId,
            String itemTitle,
            BigDecimal payAmount,
            Long couponId,
            String status,
            String traceId,
            LocalDateTime expireTime,
            LocalDateTime createTime) {}

    public record SeckillOrderEvent(
            String streamMessageId,
            long orderId,
            long userId,
            long itemId,
            String traceId) {}

    public record SeckillSubmitResult(
            @JsonFormat(shape = JsonFormat.Shape.STRING) long orderId,
            String status,
            String message,
            long latencyMs) {}

    public record BenchmarkResult(
            String mode,
            int totalRequests,
            int initialStock,
            int acceptedCount,
            int dbOrdersCreated,
            int finalDbStock,
            boolean oversold,
            double qps,
            long avgLatencyMs,
            long p99LatencyMs) {}
}
