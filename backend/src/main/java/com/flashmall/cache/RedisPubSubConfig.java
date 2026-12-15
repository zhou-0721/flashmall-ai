package com.flashmall.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 生产 Redis 模式下监听 L1 缓存失效广播，保障多节点 Caffeine 本地缓存最终一致。
 */
@Configuration
@ConditionalOnProperty(name = "flashmall.redis.enabled", havingValue = "true")
public class RedisPubSubConfig {
    private static final Logger log = LoggerFactory.getLogger(RedisPubSubConfig.class);

    @Bean
    public RedisMessageListenerContainer cacheInvalidationContainer(
            RedisConnectionFactory factory, TwoLevelCacheService cacheService) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener((message, pattern) -> {
            String key = new String(message.getBody());
            log.debug("Received L1 cache invalidation broadcast key={}", key);
            cacheService.evictLocalOnly(key);
        }, new ChannelTopic(TwoLevelCacheService.INVALIDATE_CHANNEL));
        return container;
    }
}
