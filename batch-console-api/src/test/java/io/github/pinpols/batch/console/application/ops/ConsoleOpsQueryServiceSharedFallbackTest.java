package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.config.ConsoleResourceSchedulerProperties;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.domain.ops.query.WorkerRegistryQuery;
import io.github.pinpols.batch.console.domain.ops.view.WorkerRegistryView;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleWorkerRegistryResponse;
import io.github.pinpols.batch.console.support.persistence.TenantDatabaseContext;

@DisplayName("运维查询共享 Worker 池回退可见性")
class ConsoleOpsQueryServiceSharedFallbackTest {

    @Test
    @DisplayName("租户允许共享池回退时合并展示共享池 ONLINE Worker 并标记 sharedFallback=true，且正确切换/恢复 RLS 上下文")
    void shouldIncludeSharedFallbackWorkersWhenAllowed() {
        WorkerRegistryMapper workerMapper = mock(WorkerRegistryMapper.class);
        TenantMapper tenantMapper = mock(TenantMapper.class);
        TenantDatabaseContext dbContext = mock(TenantDatabaseContext.class);
        TenantIdResolver tenantResolver = requested -> requested;

        WorkerRegistryView dedicated = worker(1L, "ta", "ta-offline-1", "OFFLINE");
        WorkerRegistryView shared = worker(2L, "default-tenant", "shared-import-1", "ONLINE");

        when(tenantMapper.selectByTenantId("ta"))
                .thenReturn(new TenantRow(1L, "ta", "TA", "ACTIVE", null, "admin", null, null, Boolean.TRUE));
        when(workerMapper.selectByQuery(any(WorkerRegistryQuery.class))).thenAnswer(inv -> {
            WorkerRegistryQuery q = inv.getArgument(0);
            return "ta".equals(q.tenantId()) ? List.of(dedicated) : List.of(shared);
        });
        when(workerMapper.countByQuery(any(WorkerRegistryQuery.class))).thenReturn(1L);

        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                tenantResolver,
                mappersWith(workerMapper),
                mock(LocalizedErrorRenderer.class),
                mock(BatchTimezoneProvider.class),
                tenantMapper,
                dbContext,
                sharedFallbackProperties("default-tenant"));

        WorkerRegistryQueryRequest request = new WorkerRegistryQueryRequest();
        request.setTenantId("ta");
        request.setPageNo(1);
        request.setPageSize(20);

        PageResponse<ConsoleWorkerRegistryResponse> result = service.workers(request);

        assertThat(result.total()).isEqualTo(2L);
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().get(0).workerCode()).isEqualTo("ta-offline-1");
        assertThat(result.items().get(0).sharedFallback()).isFalse();
        assertThat(result.items().get(1).workerCode()).isEqualTo("shared-import-1");
        assertThat(result.items().get(1).tenantId()).isEqualTo("default-tenant");
        assertThat(result.items().get(1).sharedFallback()).isTrue();

        InOrder order = inOrder(dbContext);
        order.verify(dbContext).bind("default-tenant");
        order.verify(dbContext).bind("ta");
    }

    @Test
    @DisplayName("租户关闭 allow_shared_worker_fallback 时不混入共享池 Worker")
    void shouldExcludeSharedFallbackWorkersWhenTenantOptedOut() {
        WorkerRegistryMapper workerMapper = mock(WorkerRegistryMapper.class);
        TenantMapper tenantMapper = mock(TenantMapper.class);
        TenantDatabaseContext dbContext = mock(TenantDatabaseContext.class);
        TenantIdResolver tenantResolver = requested -> requested;

        WorkerRegistryView dedicated = worker(1L, "ta", "ta-offline-1", "OFFLINE");
        when(tenantMapper.selectByTenantId("ta"))
                .thenReturn(new TenantRow(1L, "ta", "TA", "ACTIVE", null, "admin", null, null, Boolean.FALSE));
        when(workerMapper.selectByQuery(any(WorkerRegistryQuery.class))).thenReturn(List.of(dedicated));
        when(workerMapper.countByQuery(any(WorkerRegistryQuery.class))).thenReturn(1L);

        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                tenantResolver,
                mappersWith(workerMapper),
                mock(LocalizedErrorRenderer.class),
                mock(BatchTimezoneProvider.class),
                tenantMapper,
                dbContext,
                sharedFallbackProperties("default-tenant"));

        WorkerRegistryQueryRequest request = new WorkerRegistryQueryRequest();
        request.setTenantId("ta");
        request.setPageNo(1);
        request.setPageSize(20);

        PageResponse<ConsoleWorkerRegistryResponse> result = service.workers(request);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).sharedFallback()).isFalse();
        verify(dbContext, never()).bind("default-tenant");
    }

    private static ConsoleOpsQueryMappers mappersWith(WorkerRegistryMapper workerMapper) {
        return new ConsoleOpsQueryMappers(
                null, null, null, null, null, null, workerMapper, null, null, null, null, null);
    }

    private static WorkerRegistryView worker(Long id, String tenantId, String code, String status) {
        WorkerRegistryView view = new WorkerRegistryView();
        view.setId(id);
        view.setTenantId(tenantId);
        view.setWorkerCode(code);
        view.setWorkerGroup("IMPORT");
        view.setStatus(status);
        view.setHeartbeatAt(Instant.parse("2026-12-03T12:00:00Z"));
        return view;
    }

    private static ConsoleResourceSchedulerProperties sharedFallbackProperties(String tenant) {
        ConsoleResourceSchedulerProperties properties = new ConsoleResourceSchedulerProperties();
        properties.setSharedTenantFallback(tenant);
        return properties;
    }

    @Test
    @DisplayName("平台未配置共享池时只返回专属 Worker")
    void shouldReturnOnlyDedicatedWhenPlatformFallbackBlank() {
        WorkerRegistryMapper workerMapper = mock(WorkerRegistryMapper.class);
        TenantMapper tenantMapper = mock(TenantMapper.class);
        TenantIdResolver tenantResolver = requested -> requested;
        WorkerRegistryView dedicated = worker(1L, "ta", "ta-offline-1", "OFFLINE");
        when(tenantMapper.selectByTenantId("ta"))
                .thenReturn(new TenantRow(1L, "ta", "TA", "ACTIVE", null, "admin", null, null, Boolean.TRUE));
        when(workerMapper.selectByQuery(any(WorkerRegistryQuery.class))).thenReturn(List.of(dedicated));
        when(workerMapper.countByQuery(any(WorkerRegistryQuery.class))).thenReturn(1L);

        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                tenantResolver,
                mappersWith(workerMapper),
                mock(LocalizedErrorRenderer.class),
                mock(BatchTimezoneProvider.class),
                tenantMapper,
                mock(TenantDatabaseContext.class),
                new ConsoleResourceSchedulerProperties());

        WorkerRegistryQueryRequest request = new WorkerRegistryQueryRequest();
        request.setTenantId("ta");
        request.setPageNo(1);
        request.setPageSize(20);

        PageResponse<ConsoleWorkerRegistryResponse> result = service.workers(request);

        assertThat(result.total()).isEqualTo(1L);
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).sharedFallback()).isFalse();
    }
}
