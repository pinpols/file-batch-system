package io.github.pinpols.batch.console.support.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import io.github.pinpols.batch.common.redis.BatchRedisNamespace;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * RES-6 真实 Valkey 容器故障注入验证：验证 Redis 正常命中、容器停机后无异常回源以及
 * {@code batch.console.cache.failure{operation=read|write}} 指标准确递增。
 */
@DisplayName("RES-6 缓存 Redis 故障注入: 正常命中、停机回源与失败指标记录")
class ConsoleQueryCacheRedisFaultIntegrationTest {

    @Test
    @DisplayName("Valkey 容器停止后读/写缓存失败计数递增，且全部查询无异常回源成功")
    @SuppressWarnings("unchecked")
    void shouldFallbackToLoaderAndRecordFailureMetrics_whenValkeyContainerStops() {
        try (GenericContainer<?> valkey =
                new GenericContainer<>(DockerImageName.parse("valkey/valkey:8.1.10-alpine")).withExposedPorts(6379)) {
            valkey.start();

            RedisStandaloneConfiguration standalone =
                    new RedisStandaloneConfiguration(valkey.getHost(), valkey.getMappedPort(6379));
            LettuceClientConfiguration clientConfig = LettuceClientConfiguration.builder()
                    .commandTimeout(Duration.ofMillis(500))
                    .shutdownTimeout(Duration.ZERO)
                    .build();
            LettuceConnectionFactory connectionFactory = new LettuceConnectionFactory(standalone, clientConfig);
            connectionFactory.afterPropertiesSet();
            try {
                StringRedisTemplate redisTemplate = new StringRedisTemplate(connectionFactory);
                redisTemplate.afterPropertiesSet();

                SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
                ObjectProvider<MeterRegistry> registryProvider = mock(ObjectProvider.class);
                when(registryProvider.getIfAvailable()).thenReturn(meterRegistry);
                BatchRedisNamespace namespace = new BatchRedisNamespace("res6-drill");
                ConsoleQueryCacheService cacheService =
                        new ConsoleQueryCacheService(redisTemplate, registryProvider, namespace);

                AtomicInteger dbLoads = new AtomicInteger();

                // 1) 正常态：首次回源写缓存，二次命中缓存
                String first = cacheService.getOrLoad(
                        "dashboard:ta", Duration.ofSeconds(30), String.class, () -> "v-" + dbLoads.incrementAndGet());
                String second = cacheService.getOrLoad(
                        "dashboard:ta", Duration.ofSeconds(30), String.class, () -> "v-" + dbLoads.incrementAndGet());
                assertThat(first).isEqualTo("v-1");
                assertThat(second).isEqualTo("v-1");
                assertThat(dbLoads.get()).isEqualTo(1);
                assertThat(meterRegistry
                                .counter("batch.console.cache.failure", "operation", "read")
                                .count())
                        .isZero();
                assertThat(meterRegistry
                                .counter("batch.console.cache.failure", "operation", "write")
                                .count())
                        .isZero();

                // 2) 故障注入：停止 Valkey 容器，验证连续回源全部成功且 read/write 失败计数递增
                valkey.stop();

                int fallbackAttempts = 5;
                for (int i = 0; i < fallbackAttempts; i++) {
                    String value = cacheService.getOrLoad(
                            "dashboard:ta",
                            Duration.ofSeconds(30),
                            String.class,
                            () -> "fallback-" + dbLoads.incrementAndGet());
                    assertThat(value).startsWith("fallback-");
                }

                assertThat(dbLoads.get()).isEqualTo(1 + fallbackAttempts);
                assertThat(meterRegistry
                                .counter("batch.console.cache.failure", "operation", "read")
                                .count())
                        .isEqualTo(fallbackAttempts);
                assertThat(meterRegistry
                                .counter("batch.console.cache.failure", "operation", "write")
                                .count())
                        .isEqualTo(fallbackAttempts);
            } finally {
                connectionFactory.destroy();
            }
        }
    }
}
