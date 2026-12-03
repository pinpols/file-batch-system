package io.github.pinpols.batch.orchestrator.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.logging.AuditLogConstants;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.persistence.entity.TriggerRequestEntity;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.service.governance.AlertEventService;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.domain.command.AlertEmitCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.BatchDayInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.BusinessCalendarEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobExecutionLogEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;
import io.github.pinpols.batch.orchestrator.mapper.BatchDayInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobExecutionLogMapper;
import io.github.pinpols.batch.orchestrator.service.LaunchValidationService.LaunchLoadResult;

/** 批次日（Batch Day）生命周期管理：upsert、cutoff 判定、late arrival 路由、审计日志。 */
@Slf4j
@Service
@RequiredArgsConstructor
@SuppressWarnings("java:S2259")
public class LaunchBatchDayService {

    // ── duplicate literal constants ─────────────────────────────────────────
    private static final String REASON_LATE_ACCEPTED = "LATE_ACCEPTED";
    private static final int UPSERT_MAX_ATTEMPTS = 3;

    private final OrchestratorConfigCacheService configCacheService;
    private final BatchDayInstanceMapper batchDayInstanceMapper;
    private final JobExecutionLogMapper jobExecutionLogMapper;
    private final OrchestratorJobMappers jobMappers;
    private final BatchTimezoneProvider timezoneProvider;
    private final BatchDayTimePolicyResolver timePolicyResolver;
    private final BatchDateTimeSupport dateTimeSupport;
    private final AlertEventService alertEventService;
    private final PlatformTransactionManager transactionManager;

    /**
     * 批次日 upsert 入口：内部以 REQUIRES_NEW 事务逐次尝试；遇到 @Version 乐观锁冲突时 （{@link
     * OptimisticLockingFailureException}）重新读 existing 再试，最多 {@link #UPSERT_MAX_ATTEMPTS} 次， 避免把并发路径的
     * CAS 冲突反向污染外层 launch 事务（T1）。
     *
     * <p>独立事务意味着 batch_day 行可能先于外层 T1 提交；外层 T1 若因 job_instance 唯一键回滚， late_count / catchup_count 的+1
     * 会留下（记录的是"尝试"而非"成功"），权衡后可接受。
     */
    void upsertBatchDayInstance(
            LaunchRequest request,
            JobDefinitionView jobDefinition,
            String calendarCode,
            Map<String, Object> effectiveParams,
            Instant batchDaySlaDeadlineAt) {
        DataAccessException last = null;
        for (int attempt = 1; attempt <= UPSERT_MAX_ATTEMPTS; attempt++) {
            try {
                newBatchDayTransaction()
                        .executeWithoutResult(ignored -> doUpsertBatchDayInstance(
                                request, jobDefinition, calendarCode, effectiveParams, batchDaySlaDeadlineAt));
                return;
            } catch (OptimisticLockingFailureException conflict) {
                SwallowedExceptionLogger.info(
                        LaunchBatchDayService.class, "catch:OptimisticLockingFailureException", conflict);

                last = conflict;
                logUpsertRetry("cas conflict; will retry", request, attempt);
            } catch (DuplicateKeyException concurrentInsert) {
                last = concurrentInsert;
                logUpsertRetry("concurrent insert (uk_batch_day_instance); will retry as update", request, attempt);
            }
        }
        throw last;
    }

    private void logUpsertRetry(String reason, LaunchRequest request, int attempt) {
        log.info(
                "batch day upsert {}: tenantId={}, jobCode={}, bizDate={}, attempt={}/{}",
                reason,
                request == null ? null : request.tenantId(),
                request == null ? null : request.jobCode(),
                request == null ? null : request.bizDate(),
                attempt,
                UPSERT_MAX_ATTEMPTS);
    }

    /**
     * 单次 upsert 的业务决策。调用方在每个重试轮次外显式打开 {@code REQUIRES_NEW} 事务，保证 CAS
     * 冲突时只回滚本次尝试的写入，不会污染外层 launch 事务。
     */
    public void doUpsertBatchDayInstance(
            LaunchRequest request,
            JobDefinitionView jobDefinition,
            String calendarCode,
            Map<String, Object> effectiveParams,
            Instant batchDaySlaDeadlineAt) {
        if (isMissingLaunchContext(request, jobDefinition)) {
            return;
        }
        calendarCode = LaunchParamResolver.textValue(calendarCode);
        if (!EmptyValues.hasText(calendarCode)) {
            return;
        }
        BatchDayUpsertContext ctx = buildUpsertContext(request, calendarCode, effectiveParams);
        BatchDayInstanceEntity existing = batchDayInstanceMapper.selectByTenantCalendarBizDate(
                request.tenantId(), calendarCode, request.bizDate());
        if (existing == null) {
            insertNewBatchDay(request, ctx, batchDaySlaDeadlineAt);
        } else {
            updateExistingBatchDay(request, ctx, existing, batchDaySlaDeadlineAt);
        }
    }

    /** 供定向服务测试和 Workflow 引入前调用方使用的兼容重载。 */
    public void doUpsertBatchDayInstance(
            LaunchRequest request,
            JobDefinitionView jobDefinition,
            Map<String, Object> effectiveParams,
            Instant batchDaySlaDeadlineAt) {
        doUpsertBatchDayInstance(
                request,
                jobDefinition,
                jobDefinition == null ? null : jobDefinition.calendarCode(),
                effectiveParams,
                batchDaySlaDeadlineAt);
    }

    private TransactionTemplate newBatchDayTransaction() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction;
    }

    private BatchDayUpsertContext buildUpsertContext(
            LaunchRequest request, String calendarCode, Map<String, Object> effectiveParams) {
        Instant now = dateTimeSupport.nowInstant();
        Instant cutoffAt = resolveBatchDayCutoffAt(request.tenantId(), calendarCode, request.bizDate());
        String timezoneSnapshot = resolveCalendarTimezone(request.tenantId(), calendarCode);
        String dstPolicySnapshot = resolveDstPolicySnapshot(request.tenantId(), calendarCode);
        String operatorId = LaunchParamResolver.resolveOperatorId(effectiveParams);
        boolean hasOperator = EmptyValues.hasText(operatorId);
        return BatchDayUpsertContext.builder()
                .calendarCode(calendarCode)
                .now(now)
                .cutoffAt(cutoffAt)
                .timezoneSnapshot(timezoneSnapshot)
                .dstPolicySnapshot(dstPolicySnapshot)
                .auditOperatorId(hasOperator ? operatorId : AuditLogConstants.OPERATOR_ID_SYSTEM)
                .auditOperatorType(
                        hasOperator ? AuditLogConstants.OPERATOR_TYPE_REQUEST : AuditLogConstants.OPERATOR_TYPE_SYSTEM)
                .catchUpLaunch(isCatchUpLaunch(request))
                .lateAccepted(isLateAccepted(effectiveParams))
                .build();
    }

    private void insertNewBatchDay(LaunchRequest request, BatchDayUpsertContext ctx, Instant batchDaySlaDeadlineAt) {
        boolean pastCutoff = ctx.cutoffAt() != null && !ctx.now().isBefore(ctx.cutoffAt());
        String dayStatus = resolveCreateDayStatus(ctx, pastCutoff);
        String reasonCode = resolveCreateReasonCode(ctx, pastCutoff);
        BatchDayInstanceEntity newDay = BatchDayInstanceEntity.builder()
                .tenantId(request.tenantId())
                .calendarCode(ctx.calendarCode())
                .bizDate(request.bizDate())
                .dayStatus(dayStatus)
                .openAt(ctx.now())
                .cutoffAt(ctx.cutoffAt())
                .slaDeadlineAt(batchDaySlaDeadlineAt)
                .lateCount(ctx.lateAccepted() ? 1 : 0)
                .catchupCount(ctx.catchUpLaunch() ? 1 : 0)
                .timezoneSnapshot(ctx.timezoneSnapshot())
                .dstPolicySnapshot(ctx.dstPolicySnapshot())
                .frozen(false)
                .version(0L)
                .createdAt(ctx.now())
                .updatedAt(ctx.now())
                .dryRun(false)
                .build();
        batchDayInstanceMapper.insert(newDay);
        BatchDayAuditLogParam auditLog = BatchDayAuditLogParam.builder()
                .tenantId(request.tenantId())
                .traceId(request.traceId())
                .toDayStatus(dayStatus)
                .calendarCode(ctx.calendarCode())
                .bizDate(request.bizDate())
                .reasonCode(reasonCode)
                .operatorId(ctx.auditOperatorId())
                .operatorType(ctx.auditOperatorType())
                .lateCount(ctx.lateAccepted() ? 1 : 0)
                .catchupCount(ctx.catchUpLaunch() ? 1 : 0)
                .cutoffAt(ctx.cutoffAt())
                .build();
        appendBatchDayAuditLog(auditLog);
    }

    private static String resolveCreateDayStatus(BatchDayUpsertContext ctx, boolean pastCutoff) {
        if (ctx.catchUpLaunch() || ctx.lateAccepted()) {
            return "IN_FLIGHT";
        }
        return pastCutoff ? "CUTOFF" : "OPEN";
    }

    private static String resolveCreateReasonCode(BatchDayUpsertContext ctx, boolean pastCutoff) {
        if (ctx.lateAccepted()) {
            return REASON_LATE_ACCEPTED;
        }
        if (ctx.catchUpLaunch()) {
            return "CATCH_UP_LAUNCHED";
        }
        return pastCutoff ? "CUTOFF_REACHED_ON_CREATE" : "BATCH_DAY_OPENED";
    }

    private void updateExistingBatchDay(
            LaunchRequest request,
            BatchDayUpsertContext ctx,
            BatchDayInstanceEntity existing,
            Instant batchDaySlaDeadlineAt) {
        BatchDayUpdatePlan plan = planBatchDayUpdate(ctx, existing, batchDaySlaDeadlineAt);
        if (!plan.changed()) {
            return;
        }
        int rows = batchDayInstanceMapper.updateWithCas(plan.updated());
        if (rows == 0) {
            // CAS 冲突：版本与 DB 不一致；抛出由外层 upsertBatchDayInstance 的重试循环捕获
            throw new OptimisticLockingFailureException("batch_day_instance version mismatch: id="
                    + plan.updated().id()
                    + ", version="
                    + plan.updated().version());
        }
        BatchDayAuditLogParam auditLog = BatchDayAuditLogParam.builder()
                .tenantId(request.tenantId())
                .traceId(request.traceId())
                .fromDayStatus(existing.dayStatus())
                .toDayStatus(plan.updated().dayStatus())
                .calendarCode(ctx.calendarCode())
                .bizDate(request.bizDate())
                .reasonCode(plan.reasonCode() == null ? "BATCH_DAY_UPDATED" : plan.reasonCode())
                .operatorId(ctx.auditOperatorId())
                .operatorType(ctx.auditOperatorType())
                .lateCount(plan.updated().lateCount())
                .catchupCount(plan.updated().catchupCount())
                .cutoffAt(ctx.cutoffAt())
                .build();
        appendBatchDayAuditLog(auditLog);
    }

    private BatchDayUpdatePlan planBatchDayUpdate(
            BatchDayUpsertContext ctx, BatchDayInstanceEntity existing, Instant batchDaySlaDeadlineAt) {
        boolean pastCutoff = ctx.cutoffAt() != null && !ctx.now().isBefore(ctx.cutoffAt());
        boolean shouldMoveToCutoff = "OPEN".equalsIgnoreCase(existing.dayStatus()) && pastCutoff;
        boolean shouldReopen = shouldReopenBatchDay(existing.dayStatus()) || ctx.lateAccepted() || ctx.catchUpLaunch();
        BatchDayInstanceEntity updated = existing;
        boolean changed = false;
        String reasonCode = null;
        if (updated.slaDeadlineAt() == null && batchDaySlaDeadlineAt != null) {
            updated = updated.withSlaDeadlineAt(batchDaySlaDeadlineAt, ctx.now());
            changed = true;
        }
        if (updated.cutoffAt() == null && ctx.cutoffAt() != null) {
            updated = updated.withCutoffAt(ctx.cutoffAt(), ctx.now());
            changed = true;
        }
        boolean shouldCloseAtCutoff = shouldMoveToCutoff && !ctx.lateAccepted() && !ctx.catchUpLaunch();
        if (shouldCloseAtCutoff) {
            updated = updated.withDayStatus("CUTOFF", ctx.now());
            changed = true;
            reasonCode = "CUTOFF_REACHED";
        }
        if (ctx.lateAccepted()) {
            updated = updated.withLateCount(LaunchParamResolver.safeIncrement(updated.lateCount()), ctx.now());
            changed = true;
            reasonCode = REASON_LATE_ACCEPTED;
        }
        if (ctx.catchUpLaunch()) {
            updated = updated.withCatchupCount(LaunchParamResolver.safeIncrement(updated.catchupCount()), ctx.now());
            changed = true;
            reasonCode = "CATCH_UP_LAUNCHED";
        }
        if (shouldReopen) {
            updated = updated.withReopened(ctx.now());
            changed = true;
            reasonCode = resolveReopenReason(ctx);
        }
        return new BatchDayUpdatePlan(updated, changed, reasonCode);
    }

    private static String resolveReopenReason(BatchDayUpsertContext ctx) {
        if (ctx.lateAccepted()) {
            return "LATE_ACCEPTED_REOPEN";
        }
        return ctx.catchUpLaunch() ? "CATCH_UP_REOPEN" : "BATCH_DAY_REOPENED";
    }

    @Builder
    private record BatchDayUpsertContext(
            String calendarCode,
            Instant now,
            Instant cutoffAt,
            String timezoneSnapshot,
            String dstPolicySnapshot,
            String auditOperatorId,
            String auditOperatorType,
            boolean catchUpLaunch,
            boolean lateAccepted) {}

    private record BatchDayUpdatePlan(BatchDayInstanceEntity updated, boolean changed, String reasonCode) {}

    Instant resolveBatchDayCutoffAt(String tenantId, String calendarCode, LocalDate bizDate) {
        BusinessCalendarEntity calendar = configCacheService.findEnabledBusinessCalendar(tenantId, calendarCode);
        if (calendar == null) {
            return null;
        }
        return timePolicyResolver.resolveCutoffAt(calendar, bizDate);
    }

    /**
     * 创建批次日实例时快照日历 timezone；日历未绑 timezone 时回退到平台默认 （{@code batch.timezone.default-zone}，默认 {@code
     * Asia/Shanghai}），避免落 'UTC' 导致事后 cutoff 回放偏差。
     */
    String resolveCalendarTimezone(String tenantId, String calendarCode) {
        BusinessCalendarEntity calendar = configCacheService.findEnabledBusinessCalendar(tenantId, calendarCode);
        if (calendar != null && EmptyValues.hasText(calendar.timezone())) {
            return calendar.timezone();
        }
        return timezoneProvider.defaultZone().getId();
    }

    String resolveDstPolicySnapshot(String tenantId, String calendarCode) {
        BusinessCalendarEntity calendar = configCacheService.findEnabledBusinessCalendar(tenantId, calendarCode);
        return timePolicyResolver.snapshot(calendar);
    }

    Instant resolveBatchDaySlaDeadlineAt(String tenantId, String calendarCode, LocalDate bizDate) {
        BusinessCalendarEntity calendar = configCacheService.findEnabledBusinessCalendar(tenantId, calendarCode);
        if (calendar == null) {
            return null;
        }
        Integer slaOffsetMinutes = calendar.slaOffsetMin();
        if (slaOffsetMinutes == null || slaOffsetMinutes <= 0) {
            return null;
        }
        Instant cutoffAt = timePolicyResolver.resolveCutoffAt(calendar, bizDate);
        long slaOffsetSeconds = slaOffsetMinutes * 60L;
        return cutoffAt.plusSeconds(slaOffsetSeconds);
    }

    /**
     * P0-3 (2026-05-03): 之前 SETTLED/FAILED 都返回 true → 任何后续触发会无声把状态拉回 IN_FLIGHT, settled_at 重置. 财务对账
     * 看到 "已结算的日期重新变 IN_FLIGHT" 会丢锚点. 修正: SETTLED 是终态硬约束, 永不 reopen; 真要重跑必须显式 catch-up 走新批次. FAILED
     * 仍允许 reopen (因为 settle 自己会驱动 catch-up, 重跑成功就 SETTLED, 这是设计内行为).
     */
    boolean shouldReopenBatchDay(String dayStatus) {
        return "FAILED".equalsIgnoreCase(dayStatus);
    }

    boolean isPastBatchDayCutoff(BatchDayInstanceEntity batchDay, String calendarCode) {
        if (isIncompleteBatchDay(batchDay)) {
            return false;
        }
        Instant cutoffAt = batchDay.cutoffAt();
        if (cutoffAt == null) {
            cutoffAt = resolveBatchDayCutoffAt(batchDay.tenantId(), calendarCode, batchDay.bizDate());
        }
        return cutoffAt != null && !dateTimeSupport.nowInstant().isBefore(cutoffAt);
    }

    boolean isWithinLateArrivalTolerance(BatchDayInstanceEntity batchDay, String calendarCode) {
        if (batchDay == null || !EmptyValues.hasText(calendarCode)) {
            return false;
        }
        Instant cutoffAt = batchDay.cutoffAt();
        if (cutoffAt == null) {
            cutoffAt = resolveBatchDayCutoffAt(batchDay.tenantId(), calendarCode, batchDay.bizDate());
        }
        if (cutoffAt == null) {
            return false;
        }
        int lateArrivalToleranceMin = resolveLateArrivalToleranceMin(batchDay.tenantId(), calendarCode);
        long lateArrivalToleranceSeconds = Math.max(0, lateArrivalToleranceMin) * 60L;
        Instant cutoffCloseAt = cutoffAt.plusSeconds(lateArrivalToleranceSeconds);
        return !dateTimeSupport.nowInstant().isAfter(cutoffCloseAt);
    }

    Integer resolveLateArrivalToleranceMin(String tenantId, String calendarCode) {
        BusinessCalendarEntity calendar = configCacheService.findEnabledBusinessCalendar(tenantId, calendarCode);
        if (!hasValidLateArrivalTolerance(calendar)) {
            return 0;
        }
        return calendar.lateArrivalToleranceMin();
    }

    private boolean isMissingLaunchContext(LaunchRequest request, JobDefinitionView jobDefinition) {
        return request == null || request.bizDate() == null || jobDefinition == null;
    }

    private boolean isIncompleteBatchDay(BatchDayInstanceEntity batchDay) {
        return batchDay == null || batchDay.bizDate() == null || batchDay.tenantId() == null;
    }

    private boolean hasValidLateArrivalTolerance(BusinessCalendarEntity calendar) {
        return calendar != null
                && calendar.lateArrivalToleranceMin() != null
                && calendar.lateArrivalToleranceMin() >= 0;
    }

    boolean isLateAccepted(Map<String, Object> params) {
        if (params == null) {
            return false;
        }
        Object lateArrival = params.get("lateArrival");
        Object arrivalStatus = params.get("arrivalStatus");
        return LaunchParamResolver.toBoolean(lateArrival)
                && REASON_LATE_ACCEPTED.equalsIgnoreCase(LaunchParamResolver.textValue(arrivalStatus));
    }

    boolean isCatchUpLaunch(LaunchRequest request) {
        return request != null && TriggerType.CATCH_UP == request.triggerType();
    }

    /**
     * P0-2 (2026-05-03): 之前仅 EVENT 触发路径生效, SCHEDULED 严重 misfire (drift 几小时) / API 用旧 bizDate 重灌 /
     * MANUAL 操作员补单 都会绕过 cutoff 检查直接落新 instance, late_count 不增加, day_status 已 SETTLED 还能加 instance,
     * settle 永远漂移.
     *
     * <p>修正: 所有非 RERUN/CATCH_UP 的 triggerType 都跑 cutoff/容忍窗口判断. RERUN 与 CATCH_UP 显式表达 "操作员/系统知情重跑",
     * 跳过窗口检查; 其余路径 (EVENT/SCHEDULED/API/MANUAL) 都按 batch_day 状态决定走 LATE_ACCEPTED 还是翻 CATCH_UP 路由补跑.
     */
    LaunchRequest routeLateArrivalIfNeeded(LaunchRequest request, LaunchLoadResult loaded) {
        boolean lateArrivalContextIncomplete =
                request == null || loaded == null || loaded.jobDefinition() == null || request.bizDate() == null;
        if (lateArrivalContextIncomplete) {
            return request;
        }
        // RERUN / CATCH_UP 是显式的"操作员/系统知情重跑", 不走 late_arrival 窗口检查
        TriggerType triggerType = request.triggerType();
        if (triggerType == TriggerType.RERUN || triggerType == TriggerType.CATCH_UP) {
            return request;
        }
        String calendarCode = LaunchParamResolver.textValue(loaded.effectiveCalendarCode());
        if (!EmptyValues.hasText(calendarCode)) {
            return request;
        }
        BatchDayInstanceEntity batchDay = batchDayInstanceMapper.selectByTenantCalendarBizDate(
                request.tenantId(), calendarCode, request.bizDate());
        if (batchDay == null || batchDay.dayStatus() == null) {
            return request;
        }
        String dayStatus = batchDay.dayStatus();
        boolean pastCutoff = isPastBatchDayCutoff(batchDay, calendarCode);
        boolean batchDayStillAllowsLaunch =
                "IN_FLIGHT".equalsIgnoreCase(dayStatus) || ("OPEN".equalsIgnoreCase(dayStatus) && !pastCutoff);
        if (batchDayStillAllowsLaunch) {
            return request;
        }

        boolean treatAsCutoff = "CUTOFF".equalsIgnoreCase(dayStatus) || pastCutoff;
        boolean lateAccepted = treatAsCutoff && isWithinLateArrivalTolerance(batchDay, calendarCode);
        Map<String, Object> routedParams = lateArrivalParams(request, batchDay, dayStatus, lateAccepted);
        if (lateAccepted) {
            return acceptLateArrival(request, calendarCode, batchDay, routedParams);
        }
        return routeLateArrivalToCatchUp(request, loaded, calendarCode, batchDay, triggerType, routedParams);
    }

    private Map<String, Object> lateArrivalParams(
            LaunchRequest request, BatchDayInstanceEntity batchDay, String dayStatus, boolean lateAccepted) {
        Map<String, Object> routedParams = new LinkedHashMap<>();
        if (request.params() != null) {
            routedParams.putAll(request.params());
        }
        routedParams.put("lateArrival", true);
        routedParams.put("arrivalStatus", lateAccepted ? REASON_LATE_ACCEPTED : "LATE_REJECTED");
        routedParams.put("batchDayStatus", dayStatus);
        if (batchDay.cutoffAt() != null) {
            routedParams.put("batchDayCutoffAt", batchDay.cutoffAt().toString());
        }
        return routedParams;
    }

    private LaunchRequest acceptLateArrival(
            LaunchRequest request,
            String calendarCode,
            BatchDayInstanceEntity batchDay,
            Map<String, Object> routedParams) {
        String tenantId = request.tenantId();
        Integer lateArrivalToleranceMin = resolveLateArrivalToleranceMin(tenantId, calendarCode);
        routedParams.put("lateArrivalToleranceMin", lateArrivalToleranceMin);
        emitLateArrivalAlert(request, calendarCode, batchDay, "BATCH_DAY_LATE_ACCEPTED", "WARN");
        return request.toBuilder()
                .triggerType(TriggerType.EVENT)
                .params(routedParams)
                .build();
    }

    private LaunchRequest routeLateArrivalToCatchUp(
            LaunchRequest request,
            LaunchLoadResult loaded,
            String calendarCode,
            BatchDayInstanceEntity batchDay,
            TriggerType triggerType,
            Map<String, Object> routedParams) {
        // late-rejected：先 DB CAS 把当前 trigger_type 翻为 CATCH_UP. P0-2 之前 expected 仅 EVENT,
        // 现在所有非 RERUN/CATCH_UP/SUBJOB 的 triggerType 都可能进入此路径, expected 用 request 自身的 triggerType code.
        // CAS 未命中说明并发路径已改过状态, 以 DB 的最新 trigger_type 为准同步内存,
        // 避免内存持续持有过期 triggerType 误导 prepareJobInstance.
        routedParams.put("catchUpReason", "LATE_ARRIVAL_OR_CLOSED_BATCH_DAY");
        routedParams.put("originalTriggerType", triggerType.code());
        emitLateArrivalAlert(request, calendarCode, batchDay, "BATCH_DAY_LATE_REJECTED", "ERROR");
        int casRows = jobMappers.triggerRequestMapper.updateTriggerType(
                request.tenantId(), request.requestId(), TriggerType.CATCH_UP.code(), triggerType.code());
        if (casRows == 0) {
            TriggerRequestEntity latest =
                    jobMappers.triggerRequestMapper.selectByTenantAndRequestId(request.tenantId(), request.requestId());
            if (latest == null) {
                return request;
            }
            loaded.triggerRequest().setTriggerType(latest.getTriggerType());
            if (!TriggerType.CATCH_UP.code().equals(latest.getTriggerType())) {
                return request;
            }
            return request.toBuilder()
                    .triggerType(TriggerType.CATCH_UP)
                    .params(routedParams)
                    .build();
        }
        loaded.triggerRequest().setTriggerType(TriggerType.CATCH_UP.code());
        return request.toBuilder()
                .triggerType(TriggerType.CATCH_UP)
                .params(routedParams)
                .build();
    }

    @Builder
    record BatchDayAuditLogParam(
            String tenantId,
            String traceId,
            String fromDayStatus,
            String toDayStatus,
            String calendarCode,
            LocalDate bizDate,
            String reasonCode,
            String operatorId,
            String operatorType,
            Integer lateCount,
            Integer catchupCount,
            Instant cutoffAt) {}

    private void emitLateArrivalAlert(
            LaunchRequest request,
            String calendarCode,
            BatchDayInstanceEntity batchDay,
            String alertType,
            String severity) {
        Map<String, Object> detail = BatchDayAlertDetails.base(request, null);
        detail.put("calendarCode", calendarCode);
        detail.put("batchDayStatus", batchDay == null ? null : batchDay.dayStatus());
        detail.put(
                "batchDayCutoffAt",
                batchDay == null || batchDay.cutoffAt() == null
                        ? null
                        : batchDay.cutoffAt().toString());
        String resourceKey = request.tenantId()
                + ":"
                + (EmptyValues.hasText(calendarCode) ? calendarCode + ":" : "")
                + request.jobCode()
                + ":"
                + (request.bizDate() == null ? "" : request.bizDate());
        AlertEmitCommand emitRequest = AlertEmitCommand.builder()
                .tenantId(request.tenantId())
                .serviceName("batch-orchestrator")
                .alertType(alertType)
                .severity(severity)
                .title("batch day late arrival: " + alertType)
                .detailJson(JsonUtils.toJson(detail))
                .resourceKey(resourceKey)
                .traceId(request.traceId())
                .build();
        alertEventService.emit(emitRequest);
    }

    private void appendBatchDayAuditLog(BatchDayAuditLogParam p) {
        JobExecutionLogEntity logEntity = new JobExecutionLogEntity();
        logEntity.setTenantId(p.tenantId());
        logEntity.setJobInstanceId(null);
        logEntity.setJobPartitionId(null);
        logEntity.setLogLevel("INFO");
        logEntity.setLogType(AuditLogConstants.LOG_TYPE_AUDIT);
        logEntity.setTraceId(p.traceId());
        logEntity.setMessage("BATCH_DAY_INSTANCE_STATE_CHANGED");
        logEntity.setDetailRef(AuditLogConstants.DETAIL_REF_BATCH_DAY_INSTANCE);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("calendarCode", p.calendarCode());
        extra.put("bizDate", p.bizDate() == null ? null : p.bizDate().toString());
        extra.put("fromDayStatus", p.fromDayStatus());
        extra.put("toDayStatus", p.toDayStatus());
        extra.put("reasonCode", p.reasonCode());
        extra.put("operatorId", p.operatorId());
        extra.put("operatorType", p.operatorType());
        extra.put("lateCount", p.lateCount());
        extra.put("catchupCount", p.catchupCount());
        extra.put("cutoffAt", p.cutoffAt() == null ? null : p.cutoffAt().toString());
        String extraJson = JsonUtils.toJson(extra);
        logEntity.setExtraJson(extraJson);
        jobExecutionLogMapper.insert(logEntity);
    }
}
