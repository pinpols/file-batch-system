package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.orchestrator.config.ResourceSchedulerProperties;
import io.github.pinpols.batch.orchestrator.mapper.TenantDirectoryMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("共享 Worker 池回退策略")
class SharedWorkerFallbackPolicyTest {

    @Mock
    private TenantDirectoryMapper tenantDirectoryMapper;

    @Test
    @DisplayName("平台未开启共享池时直接返回 null 且不查租户表")
    void shouldReturnNull_whenPlatformFallbackBlank() {
        ResourceSchedulerProperties props = new ResourceSchedulerProperties();
        props.setSharedTenantFallback("");
        SharedWorkerFallbackPolicy policy =
                new SharedWorkerFallbackPolicy(props, tenantDirectoryMapper, Clock.systemUTC());

        assertThat(policy.resolveFallbackTenant("ta")).isNull();
        verifyNoInteractions(tenantDirectoryMapper);
    }

    @Test
    @DisplayName("租户显式关闭 allow_shared_worker_fallback 时拒绝回退")
    void shouldDenyFallback_whenTenantOptedOut() {
        ResourceSchedulerProperties props = new ResourceSchedulerProperties();
        props.setSharedTenantFallback("default-tenant");
        when(tenantDirectoryMapper.selectAllowSharedWorkerFallback("ta")).thenReturn(false);

        SharedWorkerFallbackPolicy policy =
                new SharedWorkerFallbackPolicy(props, tenantDirectoryMapper, Clock.systemUTC());

        assertThat(policy.resolveFallbackTenant("ta")).isNull();
        verify(tenantDirectoryMapper, times(1)).selectAllowSharedWorkerFallback("ta");
    }

    @Test
    @DisplayName("租户允许回退时返回共享池租户，并在 TTL 内命中缓存、过期后刷新")
    void shouldCacheAndRefreshAfterTtl() {
        ResourceSchedulerProperties props = new ResourceSchedulerProperties();
        props.setSharedTenantFallback("default-tenant");
        when(tenantDirectoryMapper.selectAllowSharedWorkerFallback("ta"))
                .thenReturn(true)
                .thenReturn(false);

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-03T12:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        SharedWorkerFallbackPolicy policy = new SharedWorkerFallbackPolicy(props, tenantDirectoryMapper, mutableClock);

        assertThat(policy.resolveFallbackTenant("ta")).isEqualTo("default-tenant");
        // 5 秒内命中缓存
        now.set(Instant.parse("2026-12-03T12:00:05Z"));
        assertThat(policy.resolveFallbackTenant("ta")).isEqualTo("default-tenant");
        verify(tenantDirectoryMapper, times(1)).selectAllowSharedWorkerFallback("ta");

        // 11 秒后过期重查，读取到新值 false
        now.set(Instant.parse("2026-12-03T12:00:11Z"));
        assertThat(policy.resolveFallbackTenant("ta")).isNull();
        verify(tenantDirectoryMapper, times(2)).selectAllowSharedWorkerFallback("ta");
    }
}
