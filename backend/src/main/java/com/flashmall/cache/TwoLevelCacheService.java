package com.flashmall.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * L1 (Caffeine 本地缓存) + L2 (Redis 分布式缓存) 两级缓存引擎：
 * 1. 防穿透：空值哨兵缓存（短 TTL）
 * 2. 防击穿：按 Key 细粒度互斥锁双重检查重建
 * 3. 防雪崩：TTL 随机抖动
 * 4. 多节点一致性：更新 DB 后删除 L2 并通过 Redis Pub/Sub 广播失效各节点 L1 缓存
 */
@Service
public class TwoLevelCacheService {
    private static final Logger log = LoggerFactory.getLogger(TwoLevelCacheService.class);
    public static final String INVALIDATE_CHANNEL = "flashmall:cache:invalidate";
    private static final String NULL_SENTINEL = "__NULL__";

    private final Cache<String, Object> l1Cache;
    private final boolean redisEnabled;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, ReentrantLock> keyLocks = new ConcurrentHashMap<>();

    private final Counter l1Hits;
    private final Counter l2Hits;
    private final Counter dbLoads;

    public TwoLevelCacheService(
            @Value("${flashmall.redis.enabled:false}") boolean redisEnabled,
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry) {
        this.redisEnabled = redisEnabled;
        this.redisTemplate = redisProvider.getIfAvailable();
        this.objectMapper = objectMapper;
        this.l1Cache = Caffeine.newBuilder()
                .maximumSize(2000)
                .expireAfterWrite(Duration.ofSeconds(45))
                .recordStats()
                .build();
        this.l1Hits = meterRegistry.counter("flashmall.cache.hit", "level", "L1");
        this.l2Hits = meterRegistry.counter("flashmall.cache.hit", "level", "L2");
        this.dbLoads = meterRegistry.counter("flashmall.cache.db_load");
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<T> getOrLoad(String key, Class<T> type, Duration baseTtl, Supplier<T> loader) {
        Object l1Val = l1Cache.getIfPresent(key);
        if (l1Val != null) {
            l1Hits.increment();
            return l1Val == NULL_SENTINEL ? Optional.empty() : Optional.of((T) l1Val);
        }

        if (redisEnabled && redisTemplate != null) {
            Optional<T> l2 = readL2(key, type);
            if (l2 != null) {
                l2Hits.increment();
                l1Cache.put(key, l2.isPresent() ? l2.get() : NULL_SENTINEL);
                return l2;
            }
        }

        // 防缓存击穿：同一热点 Key 只放一个线程回源 DB
        ReentrantLock lock = keyLocks.computeIfAbsent(key, k -> new ReentrantLock());
        lock.lock();
        try {
            Object doubleCheck = l1Cache.getIfPresent(key);
            if (doubleCheck != null) {
                l1Hits.increment();
                return doubleCheck == NULL_SENTINEL ? Optional.empty() : Optional.of((T) doubleCheck);
            }
            dbLoads.increment();
            T loaded = loader.get();
            if (loaded == null) {
                l1Cache.put(key, NULL_SENTINEL);
                writeL2(key, NULL_SENTINEL, Duration.ofSeconds(30));
                return Optional.empty();
            }
            l1Cache.put(key, loaded);
            // 防缓存雪崩：基础 TTL 上增加 0~20% 随机抖动
            long jitterSec = ThreadLocalRandom.current().nextLong(Math.max(1, baseTtl.getSeconds() / 5));
            writeL2(key, loaded, baseTtl.plusSeconds(jitterSec));
            return Optional.of(loaded);
        } finally {
            lock.unlock();
        }
    }

    public void evict(String key) {
        l1Cache.invalidate(key);
        if (redisEnabled && redisTemplate != null) {
            try {
                redisTemplate.delete(key);
                redisTemplate.convertAndSend(INVALIDATE_CHANNEL, key);
            } catch (Exception e) {
                log.warn("Failed to evict L2 cache key={}", key, e);
            }
        }
    }

    public void evictLocalOnly(String key) {
        l1Cache.invalidate(key);
    }

    public CacheStatsSnapshot stats() {
        var s = l1Cache.stats();
        return new CacheStatsSnapshot(
                (long) l1Hits.count(),
                (long) l2Hits.count(),
                (long) dbLoads.count(),
                s.hitRate(),
                l1Cache.estimatedSize());
    }

    public record CacheStatsSnapshot(long l1Hits, long l2Hits, long dbLoads, double l1HitRate, long l1Size) {}

    private <T> Optional<T> readL2(String key, Class<T> type) {
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null) {
                return null;
            }
            if (NULL_SENTINEL.equals(raw)) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(raw, type));
        } catch (Exception e) {
            log.warn("L2 cache read error key={}", key, e);
            return null;
        }
    }

    private void writeL2(String key, Object value, Duration ttl) {
        if (!redisEnabled || redisTemplate == null) {
            return;
        }
        try {
            String payload = (value == NULL_SENTINEL) ? NULL_SENTINEL : objectMapper.writeValueAsString(value);
            redisTemplate.opsForValue().set(key, payload, ttl);
        } catch (Exception e) {
            log.warn("L2 cache write error key={}", key, e);
        }
    }
}
