package io.github.pinpols.batch.orchestrator.infrastructure.timeout;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.application.service.task.JobInstanceTerminalStatusApplicationService;
import io.github.pinpols.batch.orchestrator.config.governance.BatchOrchestratorGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.command.JobInstanceTerminalStatusCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.JobInstanceEntity;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.micrometer.core.instrument.MeterRegistry;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Job-level timeout 回退强制器（ADR-参考 docs/archive/audit/orchestrator-vs-industry-2026-05-03.md §2.1）。
 *
 * <p>周期扫至少一个子 task 已 {@code RUNNING}，且首次实际执行入口 {@code execution_started_at} 已超过作业超时的实例，CAS
 * 推到 FAILED 终态。实例的 RUNNING 表示已派发，不是 worker 已执行；排队等待不能占用执行 timeout。
 *
 * <p>与 {@code PartitionLeaseReclaimScheduler} 互补：lease reclaim 回退 worker 心跳丢失（worker 宕机），timeout
 * enforcer 回退业务跑得太久（worker 在但任务卡住）。CAS 失败安静跳过（并发已推进）。
 *
 * <p>{@code timeout_seconds = 0} 表示无 timeout（默认值），不会被本 enforcer 选中。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "batch.timeout", name = "enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class JobInstanceTimeoutEnforcer {

    private final JobInstanceMapper jobInstanceMapper;
    private final BatchOrchestratorGovernanceProperties governance;
    private final OrchestratorGracefulShutdown gracefulShutdown;
    private final MeterRegistry meterRegistry;
    private final JobInstanceTerminalStatusApplicationService jobInstanceTerminalStatusApplicationService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Scheduled(fixedDelayString = "${batch.timeout.poll-interval-millis:60000}")
    @SchedulerLock(name = "job_instance_timeout_enforce", lockAtMostFor = "PT2M", lockAtLeastFor = "PT10S")
    public void enforce() {
        if (gracefulShutdown.isDraining()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            enforceTimeoutBatch();
        } catch (RuntimeException ex) {
            log.warn("timeout enforcer tick failed", ex);
        } finally {
            running.set(false);
        }
    }

    private void enforceTimeoutBatch() {
        int batchSize = Math.max(1, governance.timeout().getBatchSize());
        List<JobInstanceEntity> candidates = jobInstanceMapper.selectTimedOutCandidates(batchSize);
        if (candidates.isEmpty()) {
            return;
        }
        Instant now = BatchDateTimeSupport.utcNow();
        int failed = 0;
        for (JobInstanceEntity ji : candidates) {
            if (enforceCandidateTimeout(ji, now)) {
                failed++;
            }
        }
        if (failed > 0) {
            log.info("timeout enforcer tick: scanned={} marked_failed={}", candidates.size(), failed);
            meterRegistry.counter("batch.timeout.enforcer.failed.total").increment(failed);
        }
        if (candidates.size() >= batchSize) {
            log.warn(
                    "timeout enforcer hit batch ceiling: scanned={} batchSize={} — consider raising"
                            + " batch.timeout.batch-size or shortening interval",
                    candidates.size(),
                    batchSize);
        }
    }

    private boolean enforceCandidateTimeout(JobInstanceEntity ji, Instant now) {
        String terminalStatus = Boolean.TRUE.equals(ji.getDryRun())
                ? JobInstanceStatus.FAILED_DRY_RUN.code()
                : JobInstanceStatus.FAILED.code();
        JobInstanceTerminalStatusCommand cmd = new JobInstanceTerminalStatusCommand(
                ji.getTenantId(), ji.getId(), terminalStatus, now, ji.getVersion());
        int rows = RlsTenantContextHolder.runWithTenant(
                ji.getTenantId(),
                () -> jobInstanceTerminalStatusApplicationService.enforceTimeoutAndReconcileWorkflow(cmd));
        if (rows > 0) {
            log.warn(
                    "job_instance timeout enforced: id={} tenant={} jobCode={} executionStartedAt={} (mark"
                            + " FAILED)",
                    ji.getId(),
                    ji.getTenantId(),
                    ji.getJobCode(),
                    ji.getExecutionStartedAt());
        } else {
            log.debug(
                    "job_instance timeout CAS miss (concurrent advance): id={} tenant={}",
                    ji.getId(),
                    ji.getTenantId());
        }
        return rows > 0;
    }
}
