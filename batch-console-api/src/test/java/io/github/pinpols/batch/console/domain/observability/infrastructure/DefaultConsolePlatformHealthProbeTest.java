package io.github.pinpols.batch.console.domain.observability.infrastructure;

import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_DEGRADED;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_OPERATIONAL;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_OUTAGE;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_UNKNOWN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.CompositeHealthContributor;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthContributor;
import org.springframework.boot.health.contributor.HealthContributors;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthContributor;
import org.springframework.boot.health.contributor.ReactiveHealthIndicator;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse.ComponentStatusItem;
import io.github.pinpols.batch.console.shared.client.OrchestratorInternalRestClient;
import io.github.pinpols.batch.console.shared.client.TriggerInternalRestClient;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

@DisplayName("默认平台基础设施健康探针:控制面下游、数据库、Redis、对象存储与 Kafka 分支覆盖")
class DefaultConsolePlatformHealthProbeTest {

    private static final String CHECKED_AT = "2026-12-11T00:00:00Z";

    @Test
    @DisplayName("控制面下游健康返回 UP/DOWN/UNKNOWN 与网络异常及半开熔断映射正确")
    void shouldMapDownstreamControlPlaneStatusesAndCircuitBreakers() {
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("orchestrator").transitionToOpenState();
        registry.circuitBreaker("trigger").transitionToOpenState();
        registry.circuitBreaker("trigger").transitionToHalfOpenState();

        TriggerInternalRestClient triggerClient = mock(TriggerInternalRestClient.class);
        when(triggerClient.client()).thenReturn(stubJsonRestClient(HttpStatus.OK, "{\"status\":\"UP\"}"));

        DefaultConsolePlatformHealthProbe probe = new DefaultConsolePlatformHealthProbe(
                providerOf(registry), emptyProvider(), providerOf(triggerClient), Map.of(), Map.of(), emptyProvider());

        List<ComponentStatusItem> items = probe.probe(CHECKED_AT);
        assertThat(findByCode(items, "orchestrator").status()).isEqualTo(STATUS_OUTAGE);
        assertThat(findByCode(items, "orchestrator").circuitBreakerState()).isEqualTo("OPEN");
        assertThat(findByCode(items, "trigger").status()).isEqualTo(STATUS_DEGRADED);
        assertThat(findByCode(items, "trigger").circuitBreakerState()).isEqualTo("HALF_OPEN");
    }

    @Test
    @DisplayName("控制面下游 HTTP 返回 DOWN、自定义降级状态或抛出 RestClientException 映射正确")
    void shouldMapDownstreamHttpDownDegradedAndException() {
        OrchestratorInternalRestClient orchestratorDown = mock(OrchestratorInternalRestClient.class);
        when(orchestratorDown.client()).thenReturn(stubJsonRestClient(HttpStatus.OK, "{\"status\":\"DOWN\"}"));

        TriggerInternalRestClient triggerCustom = mock(TriggerInternalRestClient.class);
        when(triggerCustom.client()).thenReturn(stubJsonRestClient(HttpStatus.OK, "{\"status\":\"DEGRADED\"}"));

        DefaultConsolePlatformHealthProbe first = new DefaultConsolePlatformHealthProbe(
                emptyProvider(),
                providerOf(orchestratorDown),
                providerOf(triggerCustom),
                Map.of(),
                Map.of(),
                emptyProvider());

        List<ComponentStatusItem> firstItems = first.probe(CHECKED_AT);
        assertThat(findByCode(firstItems, "orchestrator").status()).isEqualTo(STATUS_OUTAGE);
        assertThat(findByCode(firstItems, "trigger").status()).isEqualTo(STATUS_DEGRADED);

        OrchestratorInternalRestClient orchestratorUp = mock(OrchestratorInternalRestClient.class);
        when(orchestratorUp.client()).thenReturn(stubJsonRestClient(HttpStatus.OK, "{\"status\":\"UP\"}"));

        TriggerInternalRestClient triggerError = mock(TriggerInternalRestClient.class);
        when(triggerError.client()).thenReturn(failingRestClient());

        DefaultConsolePlatformHealthProbe second = new DefaultConsolePlatformHealthProbe(
                emptyProvider(),
                providerOf(orchestratorUp),
                providerOf(triggerError),
                Map.of(),
                Map.of(),
                emptyProvider());

        List<ComponentStatusItem> secondItems = second.probe(CHECKED_AT);
        assertThat(findByCode(secondItems, "orchestrator").status()).isEqualTo(STATUS_OPERATIONAL);
        assertThat(findByCode(secondItems, "trigger").status()).isEqualTo(STATUS_OUTAGE);
    }

    @Test
    @DisplayName("数据库、Redis 与对象存储的缺失、DOWN、DEGRADED、异常及组合指示器映射正确")
    void shouldEvaluateDatabaseRedisObjectStoreAndCompositeContributors() {
        CircuitBreakerRegistry halfOpenRedisRegistry = CircuitBreakerRegistry.ofDefaults();
        halfOpenRedisRegistry.circuitBreaker("console-redis-rate-limit").transitionToOpenState();
        halfOpenRedisRegistry.circuitBreaker("console-redis-rate-limit").transitionToHalfOpenState();

        // 组合健康贡献者：包含空组合、UP 与 UNKNOWN(降级) 子项
        CompositeHealthContributor degradedComposite = compositeOf(List.of(
                new HealthContributors.Entry("empty", compositeOf(List.of())),
                new HealthContributors.Entry(
                        "primary", (HealthIndicator) () -> Health.up().build()),
                new HealthContributors.Entry(
                        "replica", (HealthIndicator) () -> Health.unknown().build())));

        ReactiveHealthContributor failingReactive = (ReactiveHealthIndicator) () -> {
            throw new IllegalStateException("reactive failure");
        };

        DefaultConsolePlatformHealthProbe probe = new DefaultConsolePlatformHealthProbe(
                providerOf(halfOpenRedisRegistry),
                emptyProvider(),
                emptyProvider(),
                Map.of("dbComposite", degradedComposite, "s3Health", (HealthIndicator)
                        () -> Health.unknown().build()),
                Map.of("redisReactive", failingReactive),
                emptyProvider());

        List<ComponentStatusItem> items = probe.probe(CHECKED_AT);
        assertThat(findByCode(items, "database").status()).isEqualTo(STATUS_DEGRADED);
        assertThat(findByCode(items, "redis").status()).isEqualTo(STATUS_OUTAGE);
        assertThat(findByCode(items, "object-store").status()).isEqualTo(STATUS_DEGRADED);
    }

    @Test
    @DisplayName("数据库主库 DOWN、对象存储 DOWN、Redis 熔断 OPEN 或半开缺失指示器映射正确")
    void shouldHandleOutageAndCircuitBreakerBranchesForInfra() {
        CircuitBreakerRegistry openRedisRegistry = CircuitBreakerRegistry.ofDefaults();
        openRedisRegistry.circuitBreaker("console-redis-rate-limit").transitionToOpenState();

        CompositeHealthContributor downComposite =
                compositeOf(List.of(new HealthContributors.Entry("primary", (HealthIndicator) () -> {
                    throw new IllegalStateException("db broken");
                })));

        DefaultConsolePlatformHealthProbe openProbe = new DefaultConsolePlatformHealthProbe(
                providerOf(openRedisRegistry),
                emptyProvider(),
                emptyProvider(),
                Map.of("dataSourceHealth", downComposite, "s3Health", (HealthIndicator)
                        () -> Health.down().build()),
                Map.of(),
                emptyProvider());

        List<ComponentStatusItem> openItems = openProbe.probe(CHECKED_AT);
        assertThat(findByCode(openItems, "database").status()).isEqualTo(STATUS_OUTAGE);
        assertThat(findByCode(openItems, "redis").status()).isEqualTo(STATUS_OUTAGE);
        assertThat(findByCode(openItems, "object-store").status()).isEqualTo(STATUS_OUTAGE);

        // Redis 指示器缺失 + 半开熔断 -> DEGRADED；数据库指示器全缺 -> UNKNOWN；对象存储缺失 -> OPERATIONAL
        CircuitBreakerRegistry halfOpenRegistry = CircuitBreakerRegistry.ofDefaults();
        halfOpenRegistry.circuitBreaker("console-redis-rate-limit").transitionToOpenState();
        halfOpenRegistry.circuitBreaker("console-redis-rate-limit").transitionToHalfOpenState();

        DefaultConsolePlatformHealthProbe missingProbe = new DefaultConsolePlatformHealthProbe(
                providerOf(halfOpenRegistry), emptyProvider(), emptyProvider(), Map.of(), Map.of(), emptyProvider());

        List<ComponentStatusItem> missingItems = missingProbe.probe(CHECKED_AT);
        assertThat(findByCode(missingItems, "database").status()).isEqualTo(STATUS_UNKNOWN);
        assertThat(findByCode(missingItems, "redis").status()).isEqualTo(STATUS_DEGRADED);
        assertThat(findByCode(missingItems, "object-store").status()).isEqualTo(STATUS_OPERATIONAL);

        // Redis UP 但熔断器处于 HALF_OPEN -> DEGRADED
        DefaultConsolePlatformHealthProbe halfOpenUpProbe = new DefaultConsolePlatformHealthProbe(
                providerOf(halfOpenRegistry),
                emptyProvider(),
                emptyProvider(),
                Map.of("redisIndicator", (HealthIndicator) () -> Health.up().build()),
                Map.of(),
                emptyProvider());
        assertThat(findByCode(halfOpenUpProbe.probe(CHECKED_AT), "redis").status())
                .isEqualTo(STATUS_DEGRADED);
    }

    @Test
    @DisplayName("Kafka 配置为空或已进入停机关闭状态时安全返回 UNKNOWN")
    void shouldReturnUnknownForEmptyKafkaConfigOrStoppingState() {
        KafkaAdmin emptyPropsAdmin = mock(KafkaAdmin.class);
        when(emptyPropsAdmin.getConfigurationProperties()).thenReturn(Map.of());

        DefaultConsolePlatformHealthProbe probe = new DefaultConsolePlatformHealthProbe(
                emptyProvider(), emptyProvider(), emptyProvider(), Map.of(), Map.of(), providerOf(emptyPropsAdmin));

        assertThat(findByCode(probe.probe(CHECKED_AT), "kafka").status()).isEqualTo(STATUS_UNKNOWN);

        probe.closeKafkaAdminClient();
        assertThat(findByCode(probe.probe(CHECKED_AT), "kafka").status()).isEqualTo(STATUS_UNKNOWN);
    }

    private static ComponentStatusItem findByCode(List<ComponentStatusItem> items, String code) {
        return items.stream()
                .filter(item -> code.equals(item.code()))
                .findFirst()
                .orElseThrow();
    }

    private static RestClient stubJsonRestClient(HttpStatus status, String json) {
        return RestClient.builder()
                .baseUrl("http://probe.local")
                .requestFactory((uri, httpMethod) ->
                        new org.springframework.mock.http.client.MockClientHttpRequest(httpMethod, uri) {
                            @Override
                            protected org.springframework.http.client.ClientHttpResponse executeInternal() {
                                MockClientHttpResponse response =
                                        new MockClientHttpResponse(json.getBytes(StandardCharsets.UTF_8), status);
                                response.getHeaders().add(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                                return response;
                            }
                        })
                .build();
    }

    private static RestClient failingRestClient() {
        return RestClient.builder()
                .baseUrl("http://probe.local")
                .requestFactory((uri, httpMethod) -> {
                    throw new ResourceAccessException("connection refused");
                })
                .build();
    }

    private static CompositeHealthContributor compositeOf(List<HealthContributors.Entry> entries) {
        return new CompositeHealthContributor() {
            @Override
            public HealthContributor getContributor(String name) {
                return entries.stream()
                        .filter(entry -> entry.name().equals(name))
                        .map(HealthContributors.Entry::contributor)
                        .findFirst()
                        .orElse(null);
            }

            @Override
            public Stream<HealthContributors.Entry> stream() {
                return entries.stream();
            }

            @Override
            public Iterator<HealthContributors.Entry> iterator() {
                return entries.iterator();
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> emptyProvider() {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
