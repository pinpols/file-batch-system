package io.github.pinpols.batch.orchestrator.infrastructure.startup;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.orchestrator.config.WorkerDrainProperties;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobPartitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.OutboxEventMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper;

/**
 * Orchestrator 启动后租约审计：读取 worker_registry / job_partition / outbox_event 里 <b>已经过期但仍未被回收</b> 的记录并以
 * WARN 日志告知运维。
 *
 * <p>审计范围：
 *
 * <ul>
 *   <li>{@code worker_registry} 处于 DRAINING 且 {@code drain_deadline_at < now()} —— 正常情况由 {@code
 *       WorkerDrainTimeoutScheduler} 接管，非 0 说明上次调度异常退出/未来得及跑；
 *   <li>{@code job_partition} 为 {@code READY}/{@code RUNNING}、仍持有 {@code lease_expire_at} 且早于
 *       {@code now()} —— 与 {@code PartitionLeaseReclaimScheduler} 扫描口径一致；终态分区残留 lease 不计；
 *   <li>{@code outbox_event} 卡在 PUBLISHING 且 updated_at 超 10 分钟 —— 正常情况由 OutboxPoll {@code
 *       resetStalePublishing} 每轮清 0，非 0 说明轮询本身异常退出。
 * </ul>
 *
 * <p>本组件 <b>只告警不修复</b>：修复交给各自的定时调度器（启动后几十秒内会自动跑第一轮）。 价值在于"新启动的 Pod 立即给出一个健康快照"，便于排查"刚拉起就已有残留"这类场景。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrchestratorStartupLeaseAudit {

    /** outbox 卡住判定阈值：与原 SQL `current_timestamp - interval '10 minutes'` 等价。 */
    private static final long OUTBOX_STUCK_THRESHOLD_SECONDS = 600L;

    private final WorkerRegistryMapper workerRegistryMapper;
    private final JobInstanceMapper jobInstanceMapper;
    private final JobPartitionMapper jobPartitionMapper;
    private final OutboxEventMapper outboxEventMapper;
    private final WorkerDrainProperties workerDrainProperties;

    @EventListener(ApplicationReadyEvent.class)
    public void audit() {
        try {
            RuntimeResidual residual = readRuntimeResidual();
            reportRuntimeResidual(residual);
        } catch (RuntimeException ex) {
            // 审计失败不阻塞应用启动；可能是首次启动时部分表未建（Flyway 还没跑完）
            String causeSummary = SwallowedExceptionLogger.summary(ex);
            log.warn("Startup lease audit failed (startup continues): {}", causeSummary);
        }
    }

    private record RuntimeResidual(
            long drainingStale,
            long staleOnlineWorkers,
            long decommissionedActiveClaims,
            long invalidCapabilityTags,
            long terminalActiveChildren,
            long leasesExpired,
            long outboxStuck) {}

    private RuntimeResidual readRuntimeResidual() {
        long drainingStale = workerRegistryMapper.countDrainingPastDeadline();
        long staleOnlineWorkers =
                workerRegistryMapper.countStaleOnline((long) workerDrainProperties.getHeartbeatTimeoutSeconds()
                        + workerDrainProperties.getHeartbeatGraceSeconds());
        long decommissionedActiveClaims = workerRegistryMapper.countDecommissionedWithActiveTasks();
        long invalidCapabilityTags = workerRegistryMapper.countInvalidCapabilityTags();
        long terminalActiveChildren = jobInstanceMapper.countTerminalInstancesWithActiveChildren();
        long leasesExpired =
                jobPartitionMapper.countLeaseExpired(PartitionStatus.READY.code(), PartitionStatus.RUNNING.code());
        long outboxStuck = outboxEventMapper.countStalePublishing(
                OutboxPublishStatus.PUBLISHING.code(), OUTBOX_STUCK_THRESHOLD_SECONDS);

        return new RuntimeResidual(
                drainingStale,
                staleOnlineWorkers,
                decommissionedActiveClaims,
                invalidCapabilityTags,
                terminalActiveChildren,
                leasesExpired,
                outboxStuck);
    }

    private void reportRuntimeResidual(RuntimeResidual residual) {
        boolean noRuntimeResidual = residual.drainingStale() == 0
                && residual.staleOnlineWorkers() == 0
                && residual.decommissionedActiveClaims() == 0
                && residual.invalidCapabilityTags() == 0
                && residual.terminalActiveChildren() == 0
                && residual.leasesExpired() == 0
                && residual.outboxStuck() == 0;
        if (noRuntimeResidual) {
            log.info(
                    "Startup runtime audit passed (orchestrator): no stale worker, overdue drain, or active decommissioned"
                            + " claims / invalid capability_tags / terminal active children / expired leases / long-stuck"
                            + " PUBLISHING");
            return;
        }

        // 仅存在「终态实例仍有活跃子节点」时常为重启间隙的可自愈状态，由 JobInstanceTerminalChildStateReconciler 收敛；降级为 INFO 减少噪音
        boolean onlyTerminalChildStateResidual = residual.drainingStale() == 0
                && residual.staleOnlineWorkers() == 0
                && residual.decommissionedActiveClaims() == 0
                && residual.invalidCapabilityTags() == 0
                && residual.terminalActiveChildren() > 0
                && residual.leasesExpired() == 0
                && residual.outboxStuck() == 0;
        if (onlyTerminalChildStateResidual) {
            log.info(
                    "Startup runtime audit (orchestrator): terminalActiveChildren={} (will be reconciled by"
                            + " JobInstanceTerminalChildStateReconciler; all other counters are 0)",
                    residual.terminalActiveChildren());
            return;
        }

        log.warn(
                "Startup runtime audit found residual state (orchestrator): drainingStale={}, staleOnlineWorkers={},"
                        + " decommissionedActiveClaims={}, invalidCapabilityTags={},"
                        + " terminalActiveChildren={}, leasesExpired={}, outboxStuck={}"
                        + "; this audit only reports the condition; recovery is handled by WorkerDrainTimeoutScheduler / PartitionLeaseReclaimScheduler"
                        + " / OutboxPollScheduler / JobInstanceTerminalChildStateReconciler 关联路径自动完成；"
                        + ". Check the corresponding scheduler state if this is unexpected.",
                residual.drainingStale(),
                residual.staleOnlineWorkers(),
                residual.decommissionedActiveClaims(),
                residual.invalidCapabilityTags(),
                residual.terminalActiveChildren(),
                residual.leasesExpired(),
                residual.outboxStuck());
    }
}
