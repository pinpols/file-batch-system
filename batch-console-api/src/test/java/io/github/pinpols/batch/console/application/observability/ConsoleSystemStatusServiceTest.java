package io.github.pinpols.batch.console.application.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthContributor;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthContributor;
import org.springframework.boot.health.contributor.ReactiveHealthIndicator;

import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.config.ConsoleMaintenanceProperties;
import io.github.pinpols.batch.console.config.ConsoleResourceSchedulerProperties;
import io.github.pinpols.batch.console.domain.observability.infrastructure.DefaultConsolePlatformHealthProbe;
import io.github.pinpols.batch.console.domain.ops.entity.MaintenanceStateEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleClusterDiagnosticMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.MaintenanceStateMapper;
import io.github.pinpols.batch.console.domain.ops.view.cluster.WorkerGroupCapacityView;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.maintenance.MaintenanceStateHolder;
import io.github.pinpols.batch.console.support.maintenance.MaintenanceStateHolder.MaintenanceState;
import io.github.pinpols.batch.console.support.maintenance.MaintenanceStateHolderTestSupport;
import io.github.pinpols.batch.console.support.persistence.TenantDatabaseContext;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import reactor.core.publisher.Mono;

@DisplayName("平台服务状态聚合服务:组件健康探测、熔断态汇总与状态变更事件")
class ConsoleSystemStatusServiceTest {

    @Test
    @DisplayName("所有探针健康且租户 Worker 全部在线时汇总为 OPERATIONAL")
    void shouldReportOperationalWhenAllProbesAndWorkersHealthy() {
        MaintenanceStateMapper maintenanceMapper = mock(MaintenanceStateMapper.class);
        MaintenanceStateEntity entity = new MaintenanceStateEntity();
        entity.setEnabled(false);
        entity.setReadOnly(false);
        entity.setAffectedServicesJson("[]");
        entity.setVersion(1L);
        when(maintenanceMapper.selectSingleton()).thenReturn(entity);
        MaintenanceStateHolder stateHolder =
                MaintenanceStateHolderTestSupport.initialized(new ConsoleMaintenanceProperties(), maintenanceMapper);
        stateHolder.refreshAfterApplicationReady();
        ConsoleMaintenanceApplicationService maintenanceService =
                new ConsoleMaintenanceApplicationService(stateHolder, mock(ConsoleRequestMetadataResolver.class));

        ConsoleClusterDiagnosticMapper diagnosticMapper = mock(ConsoleClusterDiagnosticMapper.class);
        when(diagnosticMapper.workerGroupCapacity("ta"))
                .thenReturn(List.of(new WorkerGroupCapacityView("default", 3L, 3L, 0L, 0L, 0L, 1L, 12L)));
        TenantIdResolver tenantResolver = mock(TenantIdResolver.class);
        when(tenantResolver.resolveTenant("ta")).thenReturn("ta");

        Map<String, HealthContributor> indicators = Map.of(
                "dbHealthContributor", (HealthIndicator) () -> Health.up().build(),
                "s3HealthIndicator", (HealthIndicator) () -> Health.up().build());
        Map<String, ReactiveHealthContributor> reactiveIndicators =
                Map.of("redisHealthContributor", (ReactiveHealthIndicator)
                        () -> Mono.just(Health.up().build()));

        ConsoleSystemStatusService service = new ConsoleSystemStatusService(
                maintenanceService,
                stateHolder,
                new DefaultConsolePlatformHealthProbe(
                        emptyProvider(),
                        emptyProvider(),
                        emptyProvider(),
                        indicators,
                        reactiveIndicators,
                        emptyProvider()),
                providerOf(diagnosticMapper),
                providerOf(tenantResolver),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                providerOf(fixedDateTime(Instant.parse("2026-12-11T00:00:00Z"))));

        var response = service.status("ta", false);

        assertThat(response.overallStatus()).isEqualTo(ConsoleSystemStatusService.OVERALL_OPERATIONAL);
        assertThat(response.components())
                .anySatisfy(item -> {
                    assertThat(item.code()).isEqualTo("workers");
                    assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OPERATIONAL);
                    assertThat(item.activeCount()).isEqualTo(3);
                    assertThat(item.totalCount()).isEqualTo(3);
                })
                .anySatisfy(item -> {
                    assertThat(item.code()).isEqualTo("database");
                    assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OPERATIONAL);
                })
                .anySatisfy(item -> {
                    assertThat(item.code()).isEqualTo("redis");
                    assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OPERATIONAL);
                })
                .anySatisfy(item -> assertThat(item.code()).isEqualTo("kafka"));
    }

    @Test
    @DisplayName("租户无专属在线 Worker 但允许共享回退且默认共享池在线时不得判为中断")
    void shouldUseSharedDefaultWorkerFallbackWhenTenantAllowsIt() {
        MaintenanceStateMapper maintenanceMapper = mock(MaintenanceStateMapper.class);
        MaintenanceStateEntity entity = new MaintenanceStateEntity();
        entity.setEnabled(false);
        entity.setReadOnly(false);
        entity.setAffectedServicesJson("[]");
        entity.setVersion(1L);
        when(maintenanceMapper.selectSingleton()).thenReturn(entity);
        MaintenanceStateHolder stateHolder =
                MaintenanceStateHolderTestSupport.initialized(new ConsoleMaintenanceProperties(), maintenanceMapper);
        stateHolder.refreshAfterApplicationReady();
        ConsoleMaintenanceApplicationService maintenanceService =
                new ConsoleMaintenanceApplicationService(stateHolder, mock(ConsoleRequestMetadataResolver.class));

        ConsoleClusterDiagnosticMapper diagnosticMapper = mock(ConsoleClusterDiagnosticMapper.class);
        when(diagnosticMapper.workerGroupCapacity("ta"))
                .thenReturn(List.of(new WorkerGroupCapacityView("default", 4L, 0L, 0L, 4L, 0L, 0L, 0L)));
        when(diagnosticMapper.workerGroupCapacity("default"))
                .thenReturn(List.of(new WorkerGroupCapacityView("default", 2L, 2L, 0L, 0L, 0L, 0L, 8L)));

        TenantIdResolver tenantResolver = mock(TenantIdResolver.class);
        when(tenantResolver.resolveTenant("ta")).thenReturn("ta");
        TenantMapper tenantMapper = mock(TenantMapper.class);
        when(tenantMapper.selectByTenantId("ta"))
                .thenReturn(new TenantRow(1L, "ta", "Tenant A", "ACTIVE", "", "admin", null, null, Boolean.TRUE));
        TenantDatabaseContext dbContext = mock(TenantDatabaseContext.class);
        ConsoleResourceSchedulerProperties schedulerProps = new ConsoleResourceSchedulerProperties();
        schedulerProps.setSharedTenantFallback("default");

        ConsoleSystemStatusService service = new ConsoleSystemStatusService(
                maintenanceService,
                stateHolder,
                new DefaultConsolePlatformHealthProbe(
                        emptyProvider(),
                        emptyProvider(),
                        emptyProvider(),
                        Map.of("dbHealthIndicator", (HealthIndicator)
                                () -> Health.up().build()),
                        Map.of("redisHealthContributor", (ReactiveHealthIndicator)
                                () -> Mono.just(Health.up().build())),
                        emptyProvider()),
                providerOf(diagnosticMapper),
                providerOf(tenantResolver),
                providerOf(tenantMapper),
                providerOf(dbContext),
                providerOf(schedulerProps),
                providerOf(fixedDateTime(Instant.parse("2026-12-11T00:00:00Z"))));

        var response = service.status("ta", false);

        assertThat(response.overallStatus()).isEqualTo(ConsoleSystemStatusService.OVERALL_OPERATIONAL);
        assertThat(response.components()).anySatisfy(item -> {
            assertThat(item.code()).isEqualTo("workers");
            assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OPERATIONAL);
            assertThat(item.activeCount()).isEqualTo(2);
            assertThat(item.totalCount()).isEqualTo(6);
        });
        InOrder order = inOrder(dbContext, diagnosticMapper);
        order.verify(dbContext).bind("default");
        order.verify(diagnosticMapper).workerGroupCapacity("default");
        order.verify(dbContext).bind("ta");
    }

    @Test
    @DisplayName("租户显式关闭共享回退且专属 Worker 全部离线时应判为 OUTAGE")
    void shouldReportWorkerOutageWhenTenantDisablesSharedFallback() {
        MaintenanceStateMapper maintenanceMapper = mock(MaintenanceStateMapper.class);
        MaintenanceStateHolder stateHolder =
                MaintenanceStateHolderTestSupport.initialized(new ConsoleMaintenanceProperties(), maintenanceMapper);
        ConsoleMaintenanceApplicationService maintenanceService =
                new ConsoleMaintenanceApplicationService(stateHolder, mock(ConsoleRequestMetadataResolver.class));

        ConsoleClusterDiagnosticMapper diagnosticMapper = mock(ConsoleClusterDiagnosticMapper.class);
        when(diagnosticMapper.workerGroupCapacity("ta"))
                .thenReturn(List.of(new WorkerGroupCapacityView("default", 4L, 0L, 0L, 4L, 0L, 0L, 0L)));
        when(diagnosticMapper.workerGroupCapacity("default"))
                .thenReturn(List.of(new WorkerGroupCapacityView("default", 2L, 2L, 0L, 0L, 0L, 0L, 8L)));

        TenantIdResolver tenantResolver = mock(TenantIdResolver.class);
        when(tenantResolver.resolveTenant("ta")).thenReturn("ta");
        TenantMapper tenantMapper = mock(TenantMapper.class);
        when(tenantMapper.selectByTenantId("ta"))
                .thenReturn(new TenantRow(1L, "ta", "Tenant A", "ACTIVE", "", "admin", null, null, Boolean.FALSE));
        ConsoleResourceSchedulerProperties schedulerProps = new ConsoleResourceSchedulerProperties();
        schedulerProps.setSharedTenantFallback("default");

        ConsoleSystemStatusService service = new ConsoleSystemStatusService(
                maintenanceService,
                stateHolder,
                new DefaultConsolePlatformHealthProbe(
                        emptyProvider(),
                        emptyProvider(),
                        emptyProvider(),
                        Map.of("dbHealthIndicator", (HealthIndicator)
                                () -> Health.up().build()),
                        Map.of(),
                        emptyProvider()),
                providerOf(diagnosticMapper),
                providerOf(tenantResolver),
                providerOf(tenantMapper),
                emptyProvider(),
                providerOf(schedulerProps),
                providerOf(fixedDateTime(Instant.parse("2026-12-11T00:00:00Z"))));

        var response = service.status("ta", false);

        assertThat(response.overallStatus()).isEqualTo(ConsoleSystemStatusService.OVERALL_PARTIAL_OUTAGE);
        assertThat(response.components()).anySatisfy(item -> {
            assertThat(item.code()).isEqualTo("workers");
            assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OUTAGE);
            assertThat(item.activeCount()).isEqualTo(0);
            assertThat(item.totalCount()).isEqualTo(4);
        });
    }

    @Test
    @DisplayName("下游熔断器 OPEN 时立即折算为 PARTIAL_OUTAGE 并记录状态变更事件")
    void shouldReportPartialOutageAndRecordEventWhenCircuitBreakerOpen() {
        MaintenanceStateMapper maintenanceMapper = mock(MaintenanceStateMapper.class);
        MaintenanceStateHolder stateHolder =
                MaintenanceStateHolderTestSupport.initialized(new ConsoleMaintenanceProperties(), maintenanceMapper);
        ConsoleMaintenanceApplicationService maintenanceService =
                new ConsoleMaintenanceApplicationService(stateHolder, mock(ConsoleRequestMetadataResolver.class));

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("orchestrator").transitionToOpenState();

        AtomicReference<Health> dbHealth = new AtomicReference<>(Health.up().build());
        Map<String, HealthContributor> indicators = Map.of(
                "dbHealthIndicator", (HealthIndicator) dbHealth::get,
                "redisHealthIndicator", (HealthIndicator) () -> Health.up().build());

        ConsoleSystemStatusService service = new ConsoleSystemStatusService(
                maintenanceService,
                stateHolder,
                new DefaultConsolePlatformHealthProbe(
                        providerOf(registry), emptyProvider(), emptyProvider(), indicators, Map.of(), emptyProvider()),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                providerOf(fixedDateTime(Instant.parse("2026-12-11T00:00:00Z"))));

        var response = service.status(null, false);

        assertThat(response.overallStatus()).isEqualTo(ConsoleSystemStatusService.OVERALL_PARTIAL_OUTAGE);
        assertThat(response.components()).anySatisfy(item -> {
            assertThat(item.code()).isEqualTo("orchestrator");
            assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_OUTAGE);
            assertThat(item.circuitBreakerState()).isEqualTo("OPEN");
        });
        assertThat(response.recentEvents()).anySatisfy(event -> {
            assertThat(event.componentCode()).isEqualTo("orchestrator");
            assertThat(event.toStatus()).isEqualTo(ConsoleSystemStatusService.STATUS_OUTAGE);
            assertThat(event.severity()).isEqualTo("danger");
        });
    }

    @Test
    @DisplayName("计划维护激活时总体状态返回 MAINTENANCE 并附加维护事件")
    void shouldOverlayActiveMaintenanceOntoOverallStatusAndEvents() {
        MaintenanceStateMapper maintenanceMapper = mock(MaintenanceStateMapper.class);
        when(maintenanceMapper.updateIfVersion(any())).thenReturn(1);
        MaintenanceStateHolder stateHolder =
                MaintenanceStateHolderTestSupport.initialized(new ConsoleMaintenanceProperties(), maintenanceMapper);
        stateHolder.update(new MaintenanceState(true, false, "数据库升级维护", null, null, List.of("orchestrator")));
        ConsoleMaintenanceApplicationService maintenanceService =
                new ConsoleMaintenanceApplicationService(stateHolder, mock(ConsoleRequestMetadataResolver.class));

        ConsoleSystemStatusService service = new ConsoleSystemStatusService(
                maintenanceService,
                stateHolder,
                new DefaultConsolePlatformHealthProbe(
                        emptyProvider(),
                        emptyProvider(),
                        emptyProvider(),
                        Map.of("dbHealthIndicator", (HealthIndicator)
                                () -> Health.up().build()),
                        Map.of(),
                        emptyProvider()),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                providerOf(fixedDateTime(Instant.parse("2026-12-11T00:00:00Z"))));

        var response = service.status(null, false);

        assertThat(response.overallStatus()).isEqualTo(ConsoleSystemStatusService.OVERALL_MAINTENANCE);
        assertThat(response.components()).anySatisfy(item -> {
            assertThat(item.code()).isEqualTo("orchestrator");
            assertThat(item.status()).isEqualTo(ConsoleSystemStatusService.STATUS_MAINTENANCE);
        });
        assertThat(response.recentEvents()).anySatisfy(event -> {
            assertThat(event.toStatus()).isEqualTo(ConsoleSystemStatusService.STATUS_MAINTENANCE);
            assertThat(event.summary()).isEqualTo("数据库升级维护");
        });
    }

    private static BatchDateTimeSupport fixedDateTime(Instant instant) {
        return new BatchDateTimeSupport(
                Clock.fixed(instant, ZoneOffset.UTC), new BatchTimezoneProvider(new BatchTimezoneProperties()));
    }

    private static <T> ObjectProvider<T> providerOf(T instance) {
        return new ObjectProvider<>() {
            @Override
            public T getObject() {
                return instance;
            }

            @Override
            public T getIfAvailable() {
                return instance;
            }

            @Override
            public T getIfUnique() {
                return instance;
            }
        };
    }

    private static <T> ObjectProvider<T> emptyProvider() {
        return providerOf(null);
    }
}
