package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import io.github.pinpols.batch.common.health.RedisEvictionPolicyStartupCheck;

@DisplayName("Redis 驱逐策略自检装配:默认开启,配置关闭后不注册")
class BatchRedisEvictionAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(BatchRedisEvictionAutoConfiguration.class))
            .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class));

    @Test
    @DisplayName("存在连接工厂且未显式关闭时注册自检")
    void shouldRegisterCheckByDefault() {
        runner.run(context -> assertThat(context).hasSingleBean(RedisEvictionPolicyStartupCheck.class));
    }

    @Test
    @DisplayName("显式关闭自检时不注册")
    void shouldNotRegisterCheckWhenDisabled() {
        runner.withPropertyValues("batch.redis.eviction-check.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(RedisEvictionPolicyStartupCheck.class));
    }
}
