package io.github.pinpols.batch.console.support.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerMetricsAutoConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 首次生产启用 resilience4j 的冒烟:验证 R4J CircuitBreaker autoconfig 在 SB4/JDK25 下能装配,并且 {@link
 * DownstreamFallback} 能从 autoconfig 提供的共享 {@link CircuitBreakerRegistry} 正常注入并跑通。
 *
 * <p>用 {@link ImportAutoConfiguration} 精确导 R4J 自家 autoconfig,绕开 batch-common 的
 * {@code @AutoConfiguration}(要 Clock / DataSource 等无关 bean),对齐 spike 的窄上下文做法。
 */
@SpringBootTest(classes = DownstreamFallbackContextSmokeTest.SmokeApp.class)
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.main.web-application-type=none")
@DisplayName("下游熔断降级组件的窄上下文冒烟:自动装配可装配,降级调用可用且指标绑定生效")
class DownstreamFallbackContextSmokeTest {

    private final DownstreamFallback downstreamFallback;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final MeterRegistry meterRegistry;

    @Autowired
    DownstreamFallbackContextSmokeTest(
            DownstreamFallback downstreamFallback,
            CircuitBreakerRegistry circuitBreakerRegistry,
            MeterRegistry meterRegistry) {
        this.downstreamFallback = downstreamFallback;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.meterRegistry = meterRegistry;
    }

    @Test
    @DisplayName("窄上下文装配成功:共享熔断注册表可注入,主调用返回成功值")
    void shouldLoadContextWithAutoconfigAndRunFallback() {
        assertThat(circuitBreakerRegistry)
                .as("R4J autoconfig must provide CircuitBreakerRegistry")
                .isNotNull();
        assertThat(downstreamFallback).isNotNull();

        String result = downstreamFallback.callOrFallback("smoke", "op", () -> "ok", ex -> "fb");
        assertThat(result).isEqualTo("ok");
    }

    /**
     * B3:光验 registry!=null + happy path 不够——若绑定链断裂(如 prod 误排除 metrics autoconfig),会「零 CB 指标而测试仍绿」。断言
     * {@code resilience4j.circuitbreaker.state} 真被埋进 registry,守护绑定链本身。
     */
    @Test
    @DisplayName("首次调用创建熔断器后,状态指标真实注册进指标注册表,守护绑定链")
    void shouldBindCircuitBreakerStateMeter_whenBreakerCreated() {
        // 触发一次调用确保 "smoke" 熔断器被创建并被 metrics binder 注册。
        downstreamFallback.callOrFallback("smoke", "op", () -> "ok", ex -> "fb");

        assertThat(meterRegistry.find("resilience4j.circuitbreaker.state").meters())
                .as("metrics autoconfig must bind circuitbreaker.state gauge for created breakers")
                .isNotEmpty();
    }

    @SpringBootConfiguration
    @EnableConfigurationProperties(DownstreamCircuitBreakerProperties.class)
    @ImportAutoConfiguration({
        CircuitBreakerAutoConfiguration.class,
        CircuitBreakerMetricsAutoConfiguration.class,
    })
    static class SmokeApp {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        DownstreamFallback downstreamFallback(
                ObjectProvider<MeterRegistry> meterRegistryProvider,
                ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistryProvider,
                DownstreamCircuitBreakerProperties properties) {
            return new DownstreamFallback(meterRegistryProvider, circuitBreakerRegistryProvider, properties);
        }
    }
}
