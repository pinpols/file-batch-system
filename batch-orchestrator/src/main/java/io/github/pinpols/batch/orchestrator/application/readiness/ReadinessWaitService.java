package io.github.pinpols.batch.orchestrator.application.readiness;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.readiness.ReadinessService;
import io.github.pinpols.batch.orchestrator.domain.command.ReadinessWaitHandoverCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.ReadinessWaitEntity;
import io.github.pinpols.batch.orchestrator.domain.param.ReadinessWaitReleaseParam;
import io.github.pinpols.batch.orchestrator.domain.param.ReadinessWaitTerminalParam;
import io.github.pinpols.batch.orchestrator.mapper.ReadinessWaitMapper;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Orchestrator 接管的 readiness 等待：保存原依赖/版本/业务日/截止时间，并在无 Quartz 回调时自行推进。
 *
 * <p>每轮扫描 PENDING 等待：
 *
 * <ul>
 *   <li>上游已就绪 → 调 Trigger 内部恢复端点重建原 fire 身份并启动，成功后标记 RELEASED；
 *   <li>未就绪且已过 deadline → 标记 TIMED_OUT（终结等待，批日结算不再被阻塞）；
 *   <li>恢复调用失败 → 保持 PENDING，下一轮重试（不吞错、不误判成功）。
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReadinessWaitService {

    static final String STATUS_PENDING = "PENDING";
    static final String STATUS_RELEASED = "RELEASED";
    static final String STATUS_TIMED_OUT = "TIMED_OUT";
    static final String STATUS_CANCELLED = "CANCELLED";
    private static final String METRIC_RELEASED = "batch.readiness.wait.released.total";
    private static final String METRIC_TIMED_OUT = "batch.readiness.wait.timeout.total";

    private final ReadinessWaitMapper readinessWaitMapper;
    private final ReadinessService readinessService;
    private final TriggerReadinessRecoveryClient recoveryClient;
    private final MeterRegistry meterRegistry;

    /** 接管一条 readiness 等待；幂等（同一 fire 身份只登记一次）。 */
    public boolean handover(ReadinessWaitHandoverCommand command) {
        boolean identityIsIncomplete = command == null
                || !EmptyValues.hasText(command.tenantId())
                || command.workflowDefinitionId() == null
                || EmptyValues.isEmpty(command.dependsOnJobCodes())
                || command.bizDate() == null
                || command.scheduledFireTime() == null
                || command.deadline() == null;
        if (identityIsIncomplete) {
            return false;
        }
        ReadinessWaitEntity wait = readinessWait(command);
        return readinessWaitMapper.insertIgnore(wait) == 1;
    }

    private ReadinessWaitEntity readinessWait(ReadinessWaitHandoverCommand command) {
        ReadinessWaitEntity wait = new ReadinessWaitEntity();
        wait.setTenantId(command.tenantId());
        wait.setWorkflowDefinitionId(command.workflowDefinitionId());
        wait.setWorkflowCode(command.workflowCode());
        wait.setCalendarCode(command.calendarCode());
        wait.setScheduleVersion(command.scheduleVersion());
        wait.setDependsOnJobCodes(normalizeDependencies(command.dependsOnJobCodes()));
        wait.setBizDate(command.bizDate());
        wait.setScheduledFireTime(command.scheduledFireTime());
        wait.setDeferredSince(command.deferredSince());
        wait.setDeadline(command.deadline());
        wait.setTraceId(command.traceId());
        if (wait.getDeferredSince() == null) {
            wait.setDeferredSince(wait.getScheduledFireTime());
        }
        if (wait.getScheduleVersion() == null) {
            wait.setScheduleVersion(0);
        }
        return wait;
    }

    /** 单轮扫描；返回本轮释放/超窗计数。 */
    public SweepOutcome sweep(int limit) {
        List<ReadinessWaitEntity> pendingWaits = readinessWaitMapper.selectDue(Math.max(1, limit));
        if (EmptyValues.isEmpty(pendingWaits)) {
            return new SweepOutcome(0, 0, 0);
        }
        Instant now = BatchDateTimeSupport.utcNow();
        int released = 0;
        int timedOut = 0;
        int deferred = 0;
        for (ReadinessWaitEntity pendingWait : pendingWaits) {
            switch (probeWait(pendingWait, now)) {
                case RELEASED -> released++;
                case TIMED_OUT -> timedOut++;
                case DEFERRED -> deferred++;
                case UNCHANGED -> {}
            }
        }
        return new SweepOutcome(released, timedOut, deferred);
    }

    private SweepDisposition probeWait(ReadinessWaitEntity pendingWait, Instant now) {
        readinessWaitMapper.recordProbe(pendingWait.getTenantId(), pendingWait.getId());
        if (allDependenciesReady(pendingWait)) {
            return recoverReadyWait(pendingWait, now);
        }
        if (now.isBefore(pendingWait.getDeadline())) {
            return SweepDisposition.DEFERRED;
        }
        if (!markTimedOut(pendingWait, now, "readiness-window-exceeded")) {
            return SweepDisposition.UNCHANGED;
        }
        log.error(
                "readiness wait exceeded its window; wait terminated and settlement unblocked:"
                        + " tenantId={}, workflowDefinitionId={}, scheduledFireTime={}, deadline={}",
                pendingWait.getTenantId(),
                pendingWait.getWorkflowDefinitionId(),
                pendingWait.getScheduledFireTime(),
                pendingWait.getDeadline());
        return SweepDisposition.TIMED_OUT;
    }

    private SweepDisposition recoverReadyWait(ReadinessWaitEntity pendingWait, Instant now) {
        TriggerReadinessRecoveryClient.RecoveryOutcome outcome = recoveryClient.recover(pendingWait);
        if (outcome == TriggerReadinessRecoveryClient.RecoveryOutcome.LAUNCHED) {
            return releaseRecoveredWait(pendingWait, now);
        }
        if (outcome != TriggerReadinessRecoveryClient.RecoveryOutcome.ALREADY_TERMINATED) {
            // NOT_READY / FAILED：保持 PENDING，避免把未启动误记为已释放。
            return SweepDisposition.DEFERRED;
        }
        // 已终结的 occurrence 不会再触发，立即解除批日结算阻塞。
        if (!markTimedOut(pendingWait, now, "occurrence-already-terminated")) {
            return SweepDisposition.UNCHANGED;
        }
        log.info(
                "readiness wait terminated because the occurrence is already settled:"
                        + " tenantId={}, workflowDefinitionId={}, scheduledFireTime={}",
                pendingWait.getTenantId(),
                pendingWait.getWorkflowDefinitionId(),
                pendingWait.getScheduledFireTime());
        return SweepDisposition.TIMED_OUT;
    }

    private SweepDisposition releaseRecoveredWait(ReadinessWaitEntity pendingWait, Instant now) {
        ReadinessWaitReleaseParam release = ReadinessWaitReleaseParam.builder()
                .tenantId(pendingWait.getTenantId())
                .id(pendingWait.getId())
                .releasedAt(now)
                .status(STATUS_RELEASED)
                .build();
        if (readinessWaitMapper.markReleased(release) != 1) {
            return SweepDisposition.UNCHANGED;
        }
        meterRegistry.counter(METRIC_RELEASED).increment();
        log.info(
                "readiness wait released and recovery driven: tenantId={}, workflowDefinitionId={},"
                        + " scheduledFireTime={}",
                pendingWait.getTenantId(),
                pendingWait.getWorkflowDefinitionId(),
                pendingWait.getScheduledFireTime());
        return SweepDisposition.RELEASED;
    }

    private boolean markTimedOut(ReadinessWaitEntity pendingWait, Instant now, String errorCode) {
        ReadinessWaitTerminalParam timeout = ReadinessWaitTerminalParam.builder()
                .tenantId(pendingWait.getTenantId())
                .id(pendingWait.getId())
                .status(STATUS_TIMED_OUT)
                .errorCode(errorCode)
                .occurredAt(now)
                .build();
        if (readinessWaitMapper.markTerminal(timeout) != 1) {
            return false;
        }
        meterRegistry.counter(METRIC_TIMED_OUT).increment();
        return true;
    }

    private enum SweepDisposition {
        RELEASED,
        TIMED_OUT,
        DEFERRED,
        UNCHANGED
    }

    /** 正常 fire 成功后由 Trigger 回调取消等待，避免重复恢复启动。 */
    public boolean cancel(String tenantId, Long workflowDefinitionId, Instant scheduledFireTime) {
        if (!EmptyValues.hasText(tenantId) || workflowDefinitionId == null || scheduledFireTime == null) {
            return false;
        }
        List<ReadinessWaitEntity> matches =
                readinessWaitMapper.selectByFireIdentity(tenantId, workflowDefinitionId, scheduledFireTime);
        boolean cancelled = false;
        for (ReadinessWaitEntity match : matches) {
            cancelled |= readinessWaitMapper.markTerminal(ReadinessWaitTerminalParam.builder()
                            .tenantId(match.getTenantId())
                            .id(match.getId())
                            .status(STATUS_CANCELLED)
                            .errorCode("fired-by-trigger")
                            .occurredAt(BatchDateTimeSupport.utcNow())
                            .build())
                    == 1;
        }
        return cancelled;
    }

    /**
     * 等待粒度是"依赖集合"：只有全部上游同批次日就绪才驱动恢复。
     *
     * <p>Trigger 主就绪闸同样遍历全部依赖；这里少查任一依赖都会提前放行，故逐项判定。
     */
    private boolean allDependenciesReady(ReadinessWaitEntity wait) {
        List<String> dependencies = splitDependencies(wait.getDependsOnJobCodes());
        for (String dependency : dependencies) {
            if (!readinessService
                    .checkJobReady(wait.getTenantId(), dependency, wait.getBizDate())
                    .ready()) {
                return false;
            }
        }
        return EmptyValues.isNotEmpty(dependencies);
    }

    private List<String> splitDependencies(String joinedDependencies) {
        if (!EmptyValues.hasText(joinedDependencies)) {
            return List.of();
        }
        return Arrays.stream(joinedDependencies.split(","))
                .map(String::trim)
                .filter(EmptyValues::hasText)
                .distinct()
                .toList();
    }

    private String normalizeDependencies(List<String> dependencies) {
        return dependencies.stream()
                .map(String::trim)
                .filter(EmptyValues::hasText)
                .distinct()
                .collect(Collectors.joining(","));
    }

    /** 单轮扫描结果。 */
    public record SweepOutcome(int released, int timedOut, int deferred) {}
}
