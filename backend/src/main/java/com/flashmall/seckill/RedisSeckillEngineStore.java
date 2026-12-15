package com.flashmall.seckill;

import com.flashmall.seckill.SeckillModels.SeckillOrderEvent;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;

/**
 * 生产级 Redis 秒杀引擎：
 * - seckill_deduct.lua: 原子校验库存 + 一人一单 + 扣减 + XADD 写入 Redis Stream
 * - seckill_rollback.lua: 超时关单原子回补库存 + 移出限购集合
 * - Redis ZSet: 精准延迟关单队列
 */
@Component
@ConditionalOnProperty(name = "flashmall.redis.enabled", havingValue = "true")
public class RedisSeckillEngineStore implements SeckillEngineStore {
    private static final Logger log = LoggerFactory.getLogger(RedisSeckillEngineStore.class);
    private static final String STREAM_KEY = "seckill:order:stream";
    private static final String CONSUMER_GROUP = "seckill-order-group";
    private static final String CONSUMER_NAME = "worker-1";
    private static final String DELAY_ZSET_KEY = "seckill:order:expire:zset";

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> deductScript;
    private final DefaultRedisScript<Long> rollbackScript;

    public RedisSeckillEngineStore(StringRedisTemplate redis) {
        this.redis = redis;
        this.deductScript = new DefaultRedisScript<>();
        this.deductScript.setLocation(new ClassPathResource("lua/seckill_deduct.lua"));
        this.deductScript.setResultType(Long.class);

        this.rollbackScript = new DefaultRedisScript<>();
        this.rollbackScript.setLocation(new ClassPathResource("lua/seckill_rollback.lua"));
        this.rollbackScript.setResultType(Long.class);
    }

    @PostConstruct
    public void ensureStreamGroup() {
        try {
            if (Boolean.FALSE.equals(redis.hasKey(STREAM_KEY))) {
                RecordId initId = redis.opsForStream().add(STREAM_KEY, Map.of("init", "1"));
                redis.opsForStream().createGroup(STREAM_KEY, ReadOffset.from("0"), CONSUMER_GROUP);
                if (initId != null) {
                    redis.opsForStream().delete(STREAM_KEY, initId);
                }
            } else {
                redis.opsForStream().createGroup(STREAM_KEY, ReadOffset.latest(), CONSUMER_GROUP);
            }
        } catch (Exception e) {
            log.debug("Redis stream group already exists or init skipped: {}", e.getMessage());
        }
    }

    @Override
    public void initItemStock(long itemId, int stock) {
        redis.opsForValue().set(stockKey(itemId), String.valueOf(stock));
        redis.delete(boughtKey(itemId));
    }

    @Override
    public int getRealtimeStock(long itemId) {
        String val = redis.opsForValue().get(stockKey(itemId));
        return val == null ? -1 : Integer.parseInt(val);
    }

    @Override
    public int atomicDeductAndEnqueue(long itemId, long userId, long orderId, String traceId) {
        Long code = redis.execute(
                deductScript,
                Arrays.asList(stockKey(itemId), boughtKey(itemId), STREAM_KEY),
                String.valueOf(userId),
                String.valueOf(orderId),
                String.valueOf(itemId),
                traceId == null ? "" : traceId);
        return code == null ? DEDUCT_OUT_OF_STOCK : code.intValue();
    }

    @Override
    public boolean atomicRollback(long itemId, long userId) {
        Long res = redis.execute(
                rollbackScript,
                Arrays.asList(stockKey(itemId), boughtKey(itemId)),
                String.valueOf(userId));
        return Long.valueOf(1L).equals(res);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<SeckillOrderEvent> pollOrderEvents(int maxBatch) {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                Consumer.from(CONSUMER_GROUP, CONSUMER_NAME),
                StreamReadOptions.empty().count(maxBatch).block(Duration.ofMillis(200)),
                StreamOffset.create(STREAM_KEY, ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        List<SeckillOrderEvent> events = new ArrayList<>();
        for (MapRecord<String, Object, Object> record : records) {
            Map<Object, Object> v = record.getValue();
            if (!v.containsKey("orderId")) {
                ackOrderEvent(record.getId().getValue());
                continue;
            }
            events.add(new SeckillOrderEvent(
                    record.getId().getValue(),
                    Long.parseLong(String.valueOf(v.get("orderId"))),
                    Long.parseLong(String.valueOf(v.get("userId"))),
                    Long.parseLong(String.valueOf(v.get("itemId"))),
                    String.valueOf(v.getOrDefault("traceId", ""))));
        }
        return events;
    }

    @Override
    public void ackOrderEvent(String streamMessageId) {
        redis.opsForStream().acknowledge(STREAM_KEY, CONSUMER_GROUP, streamMessageId);
    }

    @Override
    public void scheduleOrderExpire(long orderId, long expireEpochMillis) {
        redis.opsForZSet().add(DELAY_ZSET_KEY, String.valueOf(orderId), expireEpochMillis);
    }

    @Override
    public List<Long> pollExpiredOrderIds(long nowEpochMillis, int maxBatch) {
        Set<String> raw = redis.opsForZSet().rangeByScore(DELAY_ZSET_KEY, 0, nowEpochMillis, 0, maxBatch);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(Long::parseLong).toList();
    }

    @Override
    public void removeScheduledExpire(long orderId) {
        redis.opsForZSet().remove(DELAY_ZSET_KEY, String.valueOf(orderId));
    }

    private String stockKey(long itemId) {
        return "seckill:stock:" + itemId;
    }

    private String boughtKey(long itemId) {
        return "seckill:bought:" + itemId;
    }
}
