package io.github.pinpols.batch.common.health;

import java.util.Properties;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Redis 驱逐策略启动自检（RD-R2）：尝试 {@code CONFIG GET maxmemory-policy}，非 {@code noeviction} 时 WARN。
 *
 * <p>锁键、限流计数、幂等键都带 TTL；{@code volatile-*} 会在内存压力下优先驱逐这些正确性键， 导致双跑、限流穿透或幂等失效。自检只告警不阻断启动，托管 Redis
 * 禁用 {@code CONFIG} 时按运维基线人工确认。
 */
@Slf4j
@RequiredArgsConstructor
public class RedisEvictionPolicyStartupCheck implements ApplicationRunner {

    static final String SAFE_POLICY = "noeviction";
    static final String POLICY_KEY = "maxmemory-policy";

    private final RedisConnectionFactory connectionFactory;

    @Override
    public void run(ApplicationArguments args) {
        try (RedisConnection connection = connectionFactory.getConnection()) {
            Properties config = connection.serverCommands().getConfig(POLICY_KEY);
            String policy = config == null ? null : config.getProperty(POLICY_KEY);
            if (EmptyValues.isBlank(policy)) {
                log.info(
                        "Redis eviction policy self-check could not read {}; verify maxmemory-policy=noeviction against the operations baseline",
                        POLICY_KEY);
                return;
            }
            String normalized = policy.trim();
            if (!SAFE_POLICY.equalsIgnoreCase(normalized)) {
                log.warn(
                        "Redis {}={} is unsafe for locks, rate limits and idempotency keys; set maxmemory-policy=noeviction",
                        POLICY_KEY,
                        normalized);
                return;
            }
            log.info("Redis eviction policy self-check passed: {}={}", POLICY_KEY, normalized);
        } catch (RuntimeException ex) {
            String exceptionSummary = SwallowedExceptionLogger.summary(ex);
            log.info(
                    "Redis eviction policy self-check unavailable (CONFIG GET may be disabled): {}; verify maxmemory-policy=noeviction manually",
                    exceptionSummary);
        }
    }
}
