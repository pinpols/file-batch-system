package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.WorkerRegistryStatus;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.scheduler.SchedulerSnapshotResponse;
import io.github.pinpols.batch.orchestrator.application.scheduler.TenantSchedulerSnapshotService;
import io.github.pinpols.batch.orchestrator.config.SchedulerSnapshotProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.TenantSchedulerSnapshotEntity;
import io.github.pinpols.batch.orchestrator.domain.value.JsonbString;
import io.github.pinpols.batch.orchestrator.domain.view.TenantWorkerCountView;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.TenantQuotaPolicyMapper;
import io.github.pinpols.batch.orchestrator.mapper.TenantSchedulerSnapshotMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** 定期为每个租户持久化一行紧凑的快照记录，用于审计（公平份额 / 突发限制 / 分组负载）。 */
@Component
@RequiredArgsConstructor
public class TenantSchedulerSnapshotRecorder {

    private final TenantQuotaPolicyMapper tenantQuotaPolicyMapper;
    private final TenantSchedulerSnapshotService snapshotService;
    private final TenantSchedulerSnapshotMapper snapshotMapper;
    private final WorkerRegistryMapper workerRegistryMapper;
    private final OrchestratorGracefulShutdown gracefulShutdown;
    private final SchedulerSnapshotProperties schedulerSnapshotProperties;

    @Scheduled(fixedDelayString = "${batch.scheduler.snapshot-persist-ms:120000}")
    @SchedulerLock(name = "tenant_scheduler_snapshot", lockAtMostFor = "PT5M", lockAtLeastFor = "PT1M")
    public void persist() {
        if (gracefulShutdown.isDraining()) {
            return;
        }
        if (!schedulerSnapshotProperties.isSnapshotPersistEnabled()) {
            return;
        }
        List<String> tenantIds = tenantQuotaPolicyMapper.selectDistinctEnabledTenantIds();
        if (tenantIds.isEmpty()) {
            return;
        }
        Map<String, Long> onlineByTenant = countOnlineWorkersByTenant(tenantIds);
        List<TenantSchedulerSnapshotEntity> rows = new ArrayList<>(tenantIds.size());
        for (String tenantId : tenantIds) {
            collectTenantSnapshot(tenantId, onlineByTenant, rows);
        }
        if (!rows.isEmpty()) {
            // 批量 INSERT:单条 SQL 多 VALUES,N 次 round-trip 降为 1 次
            snapshotMapper.insertBatch(rows);
        }
    }

    private void collectTenantSnapshot(
            String tenantId, Map<String, Long> onlineByTenant, List<TenantSchedulerSnapshotEntity> rows) {
        if (EmptyValues.isBlank(tenantId)) {
            return;
        }
        // RLS Phase B：buildLive 内部走 mapper 查 quota / partition 统计；必须在绑定的租户上下文里做。
        SchedulerSnapshotResponse snap =
                RlsTenantContextHolder.runWithTenant(tenantId, () -> snapshotService.buildLive(tenantId));
        if (snap.policies().isEmpty()) {
            return;
        }
        TenantSchedulerSnapshotEntity snapshot = buildSnapshotRow(tenantId, snap, onlineByTenant);
        rows.add(snapshot);
    }

    private TenantSchedulerSnapshotEntity buildSnapshotRow(
            String tenantId, SchedulerSnapshotResponse snap, Map<String, Long> onlineByTenant) {
        SchedulerSnapshotResponse.PolicySnapshot p = snap.policies().getFirst();
        long online = onlineByTenant.getOrDefault(tenantId, 0L);
        String snapshotJson = JsonUtils.toJson(snap);
        return TenantSchedulerSnapshotEntity.builder()
                .id(null)
                .tenantId(tenantId)
                .snapshotAt(snap.generatedAt())
                .fairShareGroup(p.fairShareGroup())
                .policyCode(p.policyCode())
                .activeJobs((int) Math.min(Integer.MAX_VALUE, p.activeJobs()))
                .activePartitions((int) Math.min(Integer.MAX_VALUE, p.activePartitions()))
                .maxJobsBase(p.maxRunningJobsPerTenant())
                .burstLimit(p.burstLimit())
                .effectiveJobCap(p.effectiveTenantJobCap())
                .groupActiveJobs((int) Math.min(Integer.MAX_VALUE, p.groupActiveJobs()))
                .groupMaxJobs(p.groupSharedMaxRunningJobs())
                .quotaResetPolicy(p.quotaResetPolicy())
                .onlineWorkers((int) Math.min(Integer.MAX_VALUE, online))
                .detailJson(JsonbString.of(snapshotJson))
                .build();
    }

    private Map<String, Long> countOnlineWorkersByTenant(List<String> tenantIds) {
        // 一次 GROUP BY 查所有租户的 ONLINE worker 数,取代 N 次 countByTenantAndStatus
        Map<String, Long> onlineByTenant = new HashMap<>();
        for (TenantWorkerCountView row :
                workerRegistryMapper.countByTenantsAndStatus(tenantIds, WorkerRegistryStatus.ONLINE.code())) {
            onlineByTenant.put(row.tenantId(), row.cnt());
        }
        return onlineByTenant;
    }
}
