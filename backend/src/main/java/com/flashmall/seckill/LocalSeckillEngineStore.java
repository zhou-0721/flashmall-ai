package com.flashmall.seckill;

import com.flashmall.seckill.SeckillModels.SeckillOrderEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

@Component
@ConditionalOnProperty(name = "flashmall.redis.enabled", havingValue = "false", matchIfMissing = true)
public class LocalSeckillEngineStore implements SeckillEngineStore {
    private static final class ItemBucket {
        int stock;
        final Set<Long> boughtUsers = new HashSet<>();

        ItemBucket(int stock) {
            this.stock = stock;
        }
    }

    private final ConcurrentHashMap<Long, ItemBucket> itemBuckets = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<SeckillOrderEvent> streamQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Long, Long> delayZSet = new ConcurrentHashMap<>();
    private final AtomicLong msgSeq = new AtomicLong(1);

    @Override
    public void initItemStock(long itemId, int stock) {
        itemBuckets.put(itemId, new ItemBucket(stock));
    }

    @Override
    public int getRealtimeStock(long itemId) {
        ItemBucket bucket = itemBuckets.get(itemId);
        if (bucket == null) {
            return -1;
        }
        synchronized (bucket) {
            return bucket.stock;
        }
    }

    @Override
    public int atomicDeductAndEnqueue(long itemId, long userId, long orderId, String traceId) {
        ItemBucket bucket = itemBuckets.get(itemId);
        if (bucket == null) {
            return DEDUCT_OUT_OF_STOCK;
        }
        synchronized (bucket) {
            if (bucket.stock <= 0) {
                return DEDUCT_OUT_OF_STOCK;
            }
            if (!bucket.boughtUsers.add(userId)) {
                return DEDUCT_DUPLICATE;
            }
            bucket.stock--;
            String msgId = "local-" + msgSeq.getAndIncrement();
            streamQueue.offer(new SeckillOrderEvent(msgId, orderId, userId, itemId, traceId));
            return DEDUCT_OK;
        }
    }

    @Override
    public boolean atomicRollback(long itemId, long userId) {
        ItemBucket bucket = itemBuckets.get(itemId);
        if (bucket == null) {
            return false;
        }
        synchronized (bucket) {
            if (bucket.boughtUsers.remove(userId)) {
                bucket.stock++;
                return true;
            }
            return false;
        }
    }

    @Override
    public List<SeckillOrderEvent> pollOrderEvents(int maxBatch) {
        List<SeckillOrderEvent> batch = new ArrayList<>();
        for (int i = 0; i < maxBatch; i++) {
            SeckillOrderEvent ev = streamQueue.poll();
            if (ev == null) {
                break;
            }
            batch.add(ev);
        }
        return batch;
    }

    @Override
    public void ackOrderEvent(String streamMessageId) {
        // 本地队列出队即消费完成
    }

    @Override
    public void scheduleOrderExpire(long orderId, long expireEpochMillis) {
        delayZSet.put(orderId, expireEpochMillis);
    }

    @Override
    public List<Long> pollExpiredOrderIds(long nowEpochMillis, int maxBatch) {
        List<Long> due = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : delayZSet.entrySet()) {
            if (entry.getValue() <= nowEpochMillis) {
                due.add(entry.getKey());
                if (due.size() >= maxBatch) {
                    break;
                }
            }
        }
        return due;
    }

    @Override
    public void removeScheduledExpire(long orderId) {
        delayZSet.remove(orderId);
    }
}
