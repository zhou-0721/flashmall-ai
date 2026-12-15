package com.flashmall.seckill;

import com.flashmall.seckill.SeckillModels.SeckillOrderEvent;

import java.util.List;

/**
 * 秒杀前置原子引擎抽象：
 * - 生产模式 (flashmall.redis.enabled=true) 走 Redis Lua + Redis Stream + Redis ZSet；
 * - 本地演示/单测模式走 LocalSeckillEngineStore（完全对齐原子扣减、异步队列与延迟关单语义）。
 */
public interface SeckillEngineStore {
    int DEDUCT_OK = 0;
    int DEDUCT_OUT_OF_STOCK = 1;
    int DEDUCT_DUPLICATE = 2;

    void initItemStock(long itemId, int stock);

    int getRealtimeStock(long itemId);

    int atomicDeductAndEnqueue(long itemId, long userId, long orderId, String traceId);

    boolean atomicRollback(long itemId, long userId);

    List<SeckillOrderEvent> pollOrderEvents(int maxBatch);

    void ackOrderEvent(String streamMessageId);

    void scheduleOrderExpire(long orderId, long expireEpochMillis);

    List<Long> pollExpiredOrderIds(long nowEpochMillis, int maxBatch);

    void removeScheduledExpire(long orderId);
}
