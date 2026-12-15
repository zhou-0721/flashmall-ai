package com.flashmall.auth;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 令牌桶限流服务：Redis 启用时执行分布式 Lua 脚本，否则退化为高精度内存令牌桶。
 */
@Service
public class RateLimitService {
    private final boolean redisEnabled;
    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<Long> rateLimitScript;
    private final ConcurrentHashMap<String, LocalBucket> localBuckets = new ConcurrentHashMap<>();

    public RateLimitService(
            @Value("${flashmall.redis.enabled:false}") boolean redisEnabled,
            ObjectProvider<StringRedisTemplate> redisProvider) {
        this.redisEnabled = redisEnabled;
        this.redisTemplate = redisProvider.getIfAvailable();
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        this.rateLimitScript.setResultType(Long.class);
    }

    public boolean tryAcquire(String key, double qps, double capacity) {
        if (redisEnabled && redisTemplate != null) {
            try {
                Long res = redisTemplate.execute(
                        rateLimitScript,
                        Collections.singletonList("ratelimit:" + key),
                        String.valueOf(capacity),
                        String.valueOf(qps),
                        String.valueOf(System.currentTimeMillis()));
                return Long.valueOf(1L).equals(res);
            } catch (Exception ignored) {
                // Redis 抖动时降级本地令牌桶，保障高可用
            }
        }
        return localBuckets.computeIfAbsent(key, k -> new LocalBucket(capacity, qps)).tryAcquire();
    }

    private static final class LocalBucket {
        private final double capacity;
        private final double refillPerSec;
        private double tokens;
        private long lastRefillMillis;

        LocalBucket(double capacity, double refillPerSec) {
            this.capacity = capacity;
            this.refillPerSec = refillPerSec;
            this.tokens = capacity;
            this.lastRefillMillis = System.currentTimeMillis();
        }

        synchronized boolean tryAcquire() {
            long now = System.currentTimeMillis();
            double deltaSec = Math.max(0, now - lastRefillMillis) / 1000.0;
            tokens = Math.min(capacity, tokens + deltaSec * refillPerSec);
            lastRefillMillis = now;
            if (tokens < 1.0) {
                return false;
            }
            tokens -= 1.0;
            return true;
        }
    }
}
