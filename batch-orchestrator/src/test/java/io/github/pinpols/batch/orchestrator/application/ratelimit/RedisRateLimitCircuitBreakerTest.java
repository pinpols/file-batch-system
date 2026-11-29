package io.github.pinpols.batch.orchestrator.application.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.TokensInheritanceStrategy;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.RemoteBucketBuilder;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.github.pinpols.batch.orchestrator.config.RateLimitProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.lettuce.core.RedisCommandTimeoutException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Redis 短路熔断行为测试（用 mock {@link LettuceBasedProxyManager} 确定性驱动状态机，不依赖真 Redis）。
 *
 * <p>守护三件事：
 *
 * <ul>
 *   <li>连续 N 次 Redis 故障 → 熔断 OPEN → 后续请求 <b>不再发 Redis 命令</b>（verify getProxy 调用次数封顶）直接 fail-open，省掉
 *       requestTimeout 阻塞，方向仍是放行；
 *   <li>OPEN 窗口到期 → HALF_OPEN 探测成功 → CLOSED 恢复正常限流；
 *   <li>Redis 健康时熔断不触发，限流正常（拒绝不计失败、不误熔断）。
 * </ul>
 */
@DisplayName("限流熔断行为: 连续故障开路, 半开探测恢复与健康态不误熔断口径")
class RedisRateLimitCircuitBreakerTest {

    private static RateLimitProperties.CircuitBreaker config(int consecutiveFailures, long openWindowMillis) {
        RateLimitProperties.CircuitBreaker config = new RateLimitProperties.CircuitBreaker();
        config.setEnabled(true);
        config.setConsecutiveFailures(consecutiveFailures);
        config.setOpenWindowMillis(openWindowMillis);
        config.setHalfOpenProbes(1);
        return config;
    }

    @SuppressWarnings("unchecked")
    private static RemoteBucketBuilder<String> mockBucketBuilder(LettuceBasedProxyManager<String> proxyManager) {
        RemoteBucketBuilder<String> builder = mock(RemoteBucketBuilder.class);
        when(proxyManager.builder()).thenReturn(builder);
        when(builder.withImplicitConfigurationReplacement(anyLong(), eq(TokensInheritanceStrategy.PROPORTIONALLY)))
                .thenReturn(builder);
        return builder;
    }

    private static Supplier<BucketConfiguration> anyConfigurationSupplier() {
        return ArgumentMatchers.any();
    }

    @Test
    @DisplayName("连续 N 次 Redis 故障 → 熔断 OPEN → 后续请求短路 fail-open 且不再发 Redis 命令(无 500ms 阻塞)")
    void shouldOpenCircuitAndShortCircuit_whenFailuresSustain() {
        // arrange: getProxy 恒抛 RedisException(模拟慢故障命令级失败)
        @SuppressWarnings("unchecked")
        LettuceBasedProxyManager<String> proxyManager = mock(LettuceBasedProxyManager.class);
        RemoteBucketBuilder<String> bucketBuilder = mockBucketBuilder(proxyManager);
        when(bucketBuilder.build(anyString(), anyConfigurationSupplier()))
                .thenThrow(new RedisCommandTimeoutException("simulated sustained timeout"));
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisRateLimitCircuitBreaker circuitBreaker = new RedisRateLimitCircuitBreaker(
                config(3, 10_000L), CircuitBreakerRegistry.ofDefaults(), meterRegistry);
        TokenBucketRateLimiter limiter =
                new TokenBucketRateLimiter(proxyManager, meterRegistry, circuitBreaker, new RateLimitProperties());

        // act: 3 次故障填满窗口 → 熔断 OPEN(3 次都真发命令、都 fail-open)
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("t1", "TASK_CLAIM", 100))
                    .as("failing call %d must fail-open", i + 1)
                    .isTrue();
        }
        // 第 4 次:熔断已 OPEN,应短路——不发 Redis 命令、快速 fail-open
        long startNanos = System.nanoTime();
        boolean allowed = limiter.tryConsume("t1", "TASK_CLAIM", 100);
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;

        // assert
        assertThat(allowed).as("open circuit must still fail-open (allow)").isTrue();
        // 关键:getProxy 只被前 3 次调用,第 4 次被熔断短路——证明没再发 Redis 命令(慢故障下即省掉 requestTimeout 阻塞)
        verify(bucketBuilder, times(3)).build(anyString(), anyConfigurationSupplier());
        assertThat(elapsedMillis).as("short-circuit must be near-instant").isLessThan(100L);
        // gauge=1(OPEN)
        assertThat(meterRegistry
                        .get(RedisRateLimitCircuitBreaker.METRIC_CIRCUIT_OPEN)
                        .gauge()
                        .value())
                .isEqualTo(1.0);
        // 短路放行计 reason=circuit_open;前 3 次发了命令的故障计 reason=redis_exception
        assertThat(meterRegistry
                        .get(TokenBucketRateLimiter.METRIC_FAILOPEN)
                        .tag("reason", TokenBucketRateLimiter.FAILOPEN_REASON_CIRCUIT_OPEN)
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(meterRegistry
                        .get(TokenBucketRateLimiter.METRIC_FAILOPEN)
                        .tag("reason", TokenBucketRateLimiter.FAILOPEN_REASON_REDIS)
                        .counter()
                        .count())
                .isEqualTo(3.0);
    }

    @Test
    @DisplayName("OPEN 窗口到期 → HALF_OPEN 探测成功 → CLOSED 恢复正常限流")
    void shouldRecoverToClosed_whenHalfOpenProbeSucceeds() throws InterruptedException {
        // arrange: fail=true 时 getProxy 抛错;fail=false 时返回放行的 BucketProxy
        AtomicBoolean fail = new AtomicBoolean(true);
        BucketProxy bucketProxy = mock(BucketProxy.class);
        when(bucketProxy.tryConsume(1)).thenReturn(true);
        @SuppressWarnings("unchecked")
        LettuceBasedProxyManager<String> proxyManager = mock(LettuceBasedProxyManager.class);
        RemoteBucketBuilder<String> bucketBuilder = mockBucketBuilder(proxyManager);
        when(bucketBuilder.build(anyString(), anyConfigurationSupplier())).thenAnswer(invocation -> {
            if (fail.get()) {
                throw new RedisCommandTimeoutException("simulated timeout");
            }
            return bucketProxy;
        });
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisRateLimitCircuitBreaker circuitBreaker =
                new RedisRateLimitCircuitBreaker(config(3, 100L), CircuitBreakerRegistry.ofDefaults(), meterRegistry);
        TokenBucketRateLimiter limiter =
                new TokenBucketRateLimiter(proxyManager, meterRegistry, circuitBreaker, new RateLimitProperties());

        // act 1: 打开熔断
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("t1", "LAUNCH", 100);
        }
        assertThat(meterRegistry
                        .get(RedisRateLimitCircuitBreaker.METRIC_CIRCUIT_OPEN)
                        .gauge()
                        .value())
                .as("circuit should be OPEN after sustained failure")
                .isEqualTo(1.0);

        // act 2: Redis 恢复健康,等 OPEN 窗口(100ms)到期后 HALF_OPEN 探测成功并回到 CLOSED(gauge=0)
        fail.set(false);
        await().atMost(Duration.ofSeconds(2))
                .pollInterval(Duration.ofMillis(20))
                .untilAsserted(() -> {
                    boolean probeAllowed = limiter.tryConsume("t1", "LAUNCH", 100);
                    assertThat(probeAllowed).isTrue();
                    assertThat(meterRegistry
                                    .get(RedisRateLimitCircuitBreaker.METRIC_CIRCUIT_OPEN)
                                    .gauge()
                                    .value())
                            .as("circuit should recover to CLOSED after successful half-open probe")
                            .isEqualTo(0.0);
                });
        assertThat(limiter.tryConsume("t1", "LAUNCH", 100))
                .as("normal limiting resumes after recovery")
                .isTrue();
    }

    @Test
    @DisplayName("Redis 健康时熔断不触发,限流正常工作(拒绝不计失败,不误熔断)")
    void shouldKeepCircuitClosed_whenBackendHealthy() {
        // arrange: getProxy 返回 BucketProxy;前 2 次放行,之后拒绝(桶耗尽)
        BucketProxy bucketProxy = mock(BucketProxy.class);
        when(bucketProxy.tryConsume(1)).thenReturn(true, true, false, false, false);
        @SuppressWarnings("unchecked")
        LettuceBasedProxyManager<String> proxyManager = mock(LettuceBasedProxyManager.class);
        RemoteBucketBuilder<String> bucketBuilder = mockBucketBuilder(proxyManager);
        when(bucketBuilder.build(eq("ratelimit:t1:TASK_REPORT"), anyConfigurationSupplier()))
                .thenReturn(bucketProxy);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisRateLimitCircuitBreaker circuitBreaker = new RedisRateLimitCircuitBreaker(
                config(3, 10_000L), CircuitBreakerRegistry.ofDefaults(), meterRegistry);
        TokenBucketRateLimiter limiter =
                new TokenBucketRateLimiter(proxyManager, meterRegistry, circuitBreaker, new RateLimitProperties());

        // act + assert: 放行两次,随后连续拒绝(限流正常);拒绝是正常返回 false,不是异常 → 不计失败
        assertThat(limiter.tryConsume("t1", "TASK_REPORT", 2)).isTrue();
        assertThat(limiter.tryConsume("t1", "TASK_REPORT", 2)).isTrue();
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("t1", "TASK_REPORT", 2))
                    .as("bucket drained → reject %d", i + 1)
                    .isFalse();
        }

        // 熔断从未打开(gauge=0),getProxy 每次都真发(未短路),无任何 fail-open 计数
        assertThat(meterRegistry
                        .get(RedisRateLimitCircuitBreaker.METRIC_CIRCUIT_OPEN)
                        .gauge()
                        .value())
                .isEqualTo(0.0);
        verify(bucketBuilder, times(5)).build(anyString(), anyConfigurationSupplier());
        assertThat(meterRegistry.find(TokenBucketRateLimiter.METRIC_FAILOPEN).counter())
                .isNull();
    }
}
