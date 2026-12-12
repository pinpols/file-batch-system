package io.github.pinpols.batch.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * Redis 运行时约束配置。绑定前缀 {@code batch.redis}，只承载启动期自检开关，不改变 Spring Data Redis 连接契约。
 */
@Data
@ConfigurationProperties(prefix = "batch.redis")
public class BatchRedisProperties {

    private EvictionCheck evictionCheck = new EvictionCheck();

    /** 驱逐策略启动自检：非 {@code noeviction} 时 WARN，不阻断启动。 */
    @Data
    public static class EvictionCheck {

        /** 是否执行自检；关闭后不查询 {@code CONFIG GET maxmemory-policy}。 */
        private boolean enabled = true;
    }
}
