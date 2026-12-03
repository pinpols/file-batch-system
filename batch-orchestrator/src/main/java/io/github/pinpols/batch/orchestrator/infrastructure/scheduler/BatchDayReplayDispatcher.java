package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import java.time.Instant;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.BatchDayReplayScope;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.governance.CompensationService;
import io.github.pinpols.batch.orchestrator.application.service.replay.BatchDayReplayTerminalReconciler;
import io.github.pinpols.batch.orchestrator.config.BatchDayReplayDispatchProperties;
import io.github.pinpols.batch.orchestrator.domain.command.CompensationSubmitCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.BatchDayReplayEntryEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.BatchDayReplaySessionEntity;
import io.github.pinpols.batch.orchestrator.domain.enums.BatchDayReplayEntryStatus;
import io.github.pinpols.batch.orchestrator.domain.enums.BatchDayReplaySessionStatus;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.BatchDayReplayEntryMapper;
import io.github.pinpols.batch.orchestrator.mapper.BatchDayReplaySessionMapper;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * ADR-020 §决策 §实施分阶段 Stage 4 — RUNNING session 派发器。
 *
 * <p>每轮：
 *
 * <ul>
 *   <li>选 {@link BatchDayReplaySessionEntity#status} 为 RUNNING 的 session（OUTPUTS_ONLY 跳过 — 由 {@link
 *       io.github.pinpols.batch.orchestrator.application.service.replay.BatchDayReplayService#executeOutputsOnly}
 *       同步路径完成）；
 *   <li>对每个 session 拉一批 PENDING entries，逐条调 {@link CompensationService#submit} 触发 rerun，并把 {@code
 *       replay_session_id} 透传到 {@link CompensationSubmitCommand#replaySessionId()} → 一路到 {@code
 *       job_instance.replay_session_id}（Stage 5 终态钩子按此反查 entry）；
 *   <li>compensation submit 失败 → entry status = FAILED + 失败原因；submit 成功 → entry status = RUNNING。
 * </ul>
 *
 * <p>关键不变量：
 *
 * <ul>
 *   <li>每轮处理上限由 {@link BatchDayReplayDispatchProperties#getSessionBatchSize} + {@link
 *       BatchDayReplayDispatchProperties#getEntryBatchSize} 双控；防止一次派发过多 entry 压垮 dispatcher；
 *   <li>{@link OrchestratorGracefulShutdown#isDraining} 期间直接 skip；
 *   <li>每个 entry 的 status 推进走独立短事务（REQUIRES_NEW），避免单条失败把整批 rollback。
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BatchDayReplayDispatcher {

    private final BatchDayReplaySessionMapper sessionMapper;
    private final BatchDayReplayEntryMapper entryMapper;
    private final BatchDayReplayEntryExecutor entryExecutor;
    private final BatchDayReplayTerminalReconciler terminalReconciler;
    private final BatchDayReplayDispatchProperties properties;
    private final OrchestratorGracefulShutdown gracefulShutdown;

    @Scheduled(fixedDelayString = "${batch.replay.dispatch.poll-interval-millis:30000}")
    @SchedulerLock(
            name = "batch_day_replay_dispatch",
            lockAtMostFor = "${batch.replay.dispatch.lock-at-most-for:PT1M}",
            lockAtLeastFor = "${batch.replay.dispatch.lock-at-least-for:PT15S}")
    public void scheduledDispatch() {
        if (!properties.isEnabled() || gracefulShutdown.isDraining()) {
            return;
        }
        List<BatchDayReplaySessionEntity> running = sessionMapper.selectByStatus(
                BatchDayReplaySessionStatus.RUNNING.code(), properties.getSessionBatchSize());
        if (EmptyValues.isEmpty(running)) {
            return;
        }
        for (BatchDayReplaySessionEntity session : running) {
            dispatchEligibleSession(session);
        }
    }

    private void dispatchEligibleSession(BatchDayReplaySessionEntity session) {
        if (session == null || session.id() == null) {
            return;
        }
        if (BatchDayReplayScope.OUTPUTS_ONLY.code().equals(session.scope())) {
            // OUTPUTS_ONLY 走同步 promote 路径（BatchDayReplayService.executeOutputsOnly），dispatcher 不接管
            return;
        }
        String tenantId = session.tenantId();
        if (EmptyValues.isBlank(tenantId)) {
            return;
        }
        // RLS Phase B：dispatchSession → dispatchEntry → compensationService.submit 全链路要带租户，
        // 否则 REQUIRES_NEW entry 事务起点拿不到 app.tenant_id。try/catch 包在 runWithTenant 外以隔离单
        // session 故障。
        try {
            RlsTenantContextHolder.runWithTenant(tenantId, () -> dispatchSession(session));
        } catch (Exception failure) {
            log.warn(
                    "batch_day_replay dispatch session error: tenantId={}, sessionId={}, msg={}",
                    session.tenantId(),
                    session.id(),
                    SwallowedExceptionLogger.summary(failure));
        }
    }

    /**
     * 单 session 派发循环：拉 PENDING entries 逐条调 compensationService.submit。每条 entry 走独立 REQUIRES_NEW 事务，
     * 避免单条失败回滚整批。
     */
    void dispatchSession(BatchDayReplaySessionEntity session) {
        terminalReconciler.reconcileAdmissions(session.tenantId(), session.id());
        Instant now = BatchDateTimeSupport.utcNow();
        entryMapper.resetStaleUnboundRunning(session.id(), now.minusMillis(properties.getClaimTimeoutMillis()), now);
        List<BatchDayReplayEntryEntity> pending = entryMapper.selectBySessionAndStatus(
                session.id(),
                session.tenantId(),
                BatchDayReplayEntryStatus.PENDING.code(),
                properties.getEntryBatchSize());
        if (EmptyValues.isEmpty(pending)) {
            return;
        }
        for (BatchDayReplayEntryEntity entry : pending) {
            if (entry == null || entry.id() == null) {
                continue;
            }
            try {
                entryExecutor.dispatch(session, entry);
            } catch (Exception entryFailure) {
                try {
                    entryExecutor.markFailed(session, entry, entryFailure);
                } catch (Exception markFailure) {
                    log.error(
                            "batch_day_replay entry failure could not be persisted: sessionId={}, entryId={},"
                                    + " jobCode={}, dispatchMsg={}, markMsg={}",
                            session.id(),
                            entry.id(),
                            entry.jobCode(),
                            SwallowedExceptionLogger.summary(entryFailure),
                            SwallowedExceptionLogger.summary(markFailure));
                }
            }
        }
    }
}
