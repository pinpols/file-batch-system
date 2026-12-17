package io.github.pinpols.batch.console.domain.ops.infrastructure;

import java.util.List;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.application.ops.OutboxCleanupProxyResponse;
import io.github.pinpols.batch.console.application.ops.OutboxRepublishProxyResponse;
import io.github.pinpols.batch.console.application.realtime.ConsoleRealtimeEventPort;
import io.github.pinpols.batch.console.domain.ops.application.ConsoleOutboxOpsApplicationService;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxCleanupResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxRepublishResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxStatsResponse;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

/**
 * Console outbox 运维应用层：stats 仍在本地直接 SELECT，cleanup / republish 转发到 orchestrator。
 *
 * <p>转发原因：docs/agent-baseline.md「Orchestrator 是唯一状态主机」硬约束 — outbox_event 是分发主链的核心环节， console 不能直接
 * UPDATE/DELETE。改由 orchestrator 在自己 @Transactional 边界里执行。
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleOutboxOpsApplicationService implements ConsoleOutboxOpsApplicationService {

    private final TenantIdResolver tenantGuard;
    private final ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper;
    private final ConsoleRealtimeEventPort domainEventPublisher;
    private final ConsoleOrchestratorPort orchestratorProxy;
    private final ConsoleQueryCacheService cacheService;

    @Override
    public ConsoleOutboxStatsResponse stats(String tenantId) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                "dashboard:" + ConsoleQueryCacheService.keySegment(resolved) + ":outbox-stats",
                ConsoleQueryCacheService.DASHBOARD_TTL,
                ConsoleOutboxStatsResponse.class,
                () -> new ConsoleOutboxStatsResponse(resolved, consoleOutboxEventReadMapper.statsByStatus(resolved)));
    }

    @Override
    public ConsoleOutboxCleanupResponse cleanup(String tenantId, int retainDays) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        OutboxCleanupProxyResponse result = orchestratorProxy.outboxCleanup(resolved, retainDays);
        domainEventPublisher.publishChanged(resolved, "outbox-deliveries", "outbox-cleanup");
        cacheService.evictDashboard(resolved);
        return new ConsoleOutboxCleanupResponse(resolved, retainDays, result.published(), result.giveUp());
    }

    @Override
    public ConsoleOutboxRepublishResponse republish(String tenantId, List<Long> ids) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        OutboxRepublishProxyResponse result = orchestratorProxy.outboxRepublish(resolved, ids);
        domainEventPublisher.publishChanged(resolved, "outbox-retries", "outbox-republish");
        domainEventPublisher.publishChanged(resolved, "outbox-deliveries", "outbox-republish");
        cacheService.evictDashboard(resolved);
        return new ConsoleOutboxRepublishResponse(resolved, ids.size(), result.reset());
    }
}
