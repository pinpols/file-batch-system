package io.github.pinpols.batch.orchestrator.infrastructure.sensor;

import java.time.Instant;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorStateMachine;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * ADR-028 S3：周期扫到期 WAIT 节点 → 调 {@link SensorStateMachine}。
 *
 * <p>单 tick 上限 {@link #MAX_PER_TICK} 防压垮 DB；ShedLock 降低重复扫描，单节点事务中的条件认领
 * 再校验到期状态，防止扫描锁释放后旧候选被并发重复探测。
 *
 * <p>每节点用独立事务执行（{@link Propagation#REQUIRES_NEW}），避免单个故障节点拖挂整 tick。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "batch.sensor.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class SensorPollScheduler {

    private static final int MAX_PER_TICK = 50;

    private final SensorProbeTransactionExecutor transactionExecutor;
    private final SensorProperties props;
    private final OrchestratorGracefulShutdown gracefulShutdown;
    // RLS Phase B：workflow_node_run 实体没 tenantId，先通过 workflow_run（selectByIdAnyTenant
    // RLS-bypass）解出 tenant，再绑定 holder 跑 probeOne。
    private final WorkflowRunMapper workflowRunMapper;

    // fixedDelay 的第一次会在启动后立刻执行。默认 PT0S 保持该行为；测试把首次扫描推迟，
    // 才能按显式 scan() 观察仍在 RUNNING 的 WAIT，而不是被启动 tick 提前终结。
    @Scheduled(
            initialDelayString = "${batch.sensor.scan-initial-delay:PT0S}",
            fixedDelayString = "${batch.sensor.scan-interval:PT10S}")
    @SchedulerLock(name = "sensor_poll", lockAtMostFor = "PT5M", lockAtLeastFor = "PT1S")
    public void scheduledScan() {
        scan();
    }

    /** 业务入口：scheduled / 手工调用都走此方法；测试时直接调可绕开 ShedLock。 */
    public void scan() {
        if (gracefulShutdown.isDraining()) {
            return;
        }
        Instant scannedAt = BatchDateTimeSupport.utcNow();
        List<WorkflowNodeRunEntity> due = transactionExecutor.fetchDue(scannedAt, MAX_PER_TICK);
        if (due.isEmpty()) {
            return;
        }
        log.debug("Sensor scheduler tick: {} due WAIT nodes (interval={})", due.size(), props.getScanInterval());
        for (WorkflowNodeRunEntity nodeRun : due) {
            try {
                // 先解 tenantId（workflow_run.selectByIdAnyTenant 走 RLS-bypass，安全）。
                String tenantId = resolveTenantId(nodeRun);
                if (EmptyValues.isBlank(tenantId)) {
                    // 所属工作流缺失或租户不可解析时不能在无租户上下文下执行状态变更。
                    log.warn(
                            "Skipping WAIT sensor probe because owning tenant could not be resolved:"
                                    + " nodeRunId={}, workflowRunId={}",
                            nodeRun.getId(),
                            nodeRun.getWorkflowRunId());
                    continue;
                }
                RlsTenantContextHolder.runWithTenant(tenantId, () -> transactionExecutor.probeOne(nodeRun, scannedAt));
            } catch (Exception e) {
                // R2-P2-6：e.toString() 只给类名 + message 不带 stack；sensor policy 内部 NPE 等代码缺陷
                // 会留下数千行无 actionable 信息的 warn。带 stack 让运维能直接定位根因。
                log.warn("Sensor probe tick failed nodeRunId={}", nodeRun.getId(), e);
            }
        }
    }

    /** 通过 selectByIdAnyTenant 解出 nodeRun 所属 workflow_run 的 tenantId；找不到返回 null。 */
    private String resolveTenantId(WorkflowNodeRunEntity nodeRun) {
        if (nodeRun == null || nodeRun.getWorkflowRunId() == null) {
            return null;
        }
        WorkflowRunEntity wfRun = workflowRunMapper.selectByIdAnyTenant(nodeRun.getWorkflowRunId());
        return wfRun == null ? null : wfRun.getTenantId();
    }
}
