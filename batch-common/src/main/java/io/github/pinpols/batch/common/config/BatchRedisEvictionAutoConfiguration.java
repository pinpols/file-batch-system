package io.github.pinpols.batch.common.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import io.github.pinpols.batch.common.health.RedisEvictionPolicyStartupCheck;

/**
 * Redis 驱逐策略启动自检装配。只有存在 {@link RedisConnectionFactory} 时才挂载，且自检异常只记录日志、不阻断启动。
 */
@AutoConfiguration(after = DataRedisAutoConfiguration.class)
@ConditionalOnClass({RedisConnectionFactory.class, DataRedisAutoConfiguration.class})
@EnableConfigurationProperties(BatchRedisProperties.class)
public class BatchRedisEvictionAutoConfiguration {

    @Bean
    @ConditionalOnBean(RedisConnectionFactory.class)
    @ConditionalOnMissingBean(RedisEvictionPolicyStartupCheck.class)
    @ConditionalOnProperty(
            prefix = "batch.redis.eviction-check",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public RedisEvictionPolicyStartupCheck redisEvictionPolicyStartupCheck(RedisConnectionFactory connectionFactory) {
        return new RedisEvictionPolicyStartupCheck(connectionFactory);
    }
}
