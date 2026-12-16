package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.pinpols.batch.common.enums.BatchLifecycleStatus;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;

/**
 * 纯 Java 确定性诊断规则评估器（首批支持 {@link DiagnosisScenario#JOB_FAILED} 与 {@link DiagnosisScenario#JOB_STUCK}）。
 *
 * <p>核心约束：
 *
 * <ul>
 *   <li>严格区分 {@link FactAvailability#KNOWN} 与缺测/超时/过期/冲突/无权限，禁止缺测填零或由无权限字段反推对象存在。
 *   <li>当 {@code HAS_NEWER_ATTEMPT=true} 时不把旧尝试失败或卡住状态当成当前状态。
 *   <li>当本组在线 Worker 为 0 但共享池回退未知时，仅产出待核查发现与检查项，不得断言无可用节点。
 *   <li>所有 {@link AllowedCheck#requiredRefs()} 严格绑定当前快照中已产出的发现 ID 或非 {@code UNAUTHORIZED} 事实 ID。
 * </ul>
 */
public final class DefaultDiagnosisRuleEvaluator implements DiagnosisRuleEvaluator {

    private static final Set<String> FAILED_STATUSES = Set.of(
            JobInstanceStatus.FAILED.code(),
            JobInstanceStatus.PARTIAL_FAILED.code(),
            JobInstanceStatus.FAILED_DRY_RUN.code());
    private static final Set<String> TERMINAL_STATUSES = buildTerminalStatuses();

    private static Set<String> buildTerminalStatuses() {
        Set<String> statuses = new LinkedHashSet<>(JobInstanceStatus.terminalCodes());
        statuses.add("SKIPPED");
        return Set.copyOf(statuses);
    }

    private static boolean isFailedStatus(String rawStatus) {
        if (rawStatus == null) {
            return false;
        }
        String normalized = rawStatus.trim().toUpperCase(Locale.ROOT);
        if (FAILED_STATUSES.contains(normalized)) {
            return true;
        }
        for (JobInstanceStatus status : JobInstanceStatus.values()) {
            if (status.code().equals(normalized)) {
                return status.lifecycle() == BatchLifecycleStatus.FAILED;
            }
        }
        return false;
    }

    @Override
    public RuleEvaluationOutcome evaluate(DiagnosisScenario scenario, List<EvidenceFact> facts, Instant now) {
        Objects.requireNonNull(scenario, "scenario must not be null");
        List<EvidenceFact> safeFacts = facts == null ? List.of() : facts;
        EvaluationContext ctx = new EvaluationContext(safeFacts, now);

        evaluateSnapshotAnomalies(ctx);
        if (ctx.hasConflict()) {
            return ctx.toOutcome();
        }

        if (scenario == DiagnosisScenario.WORKFLOW_RUN) {
            evaluateWorkflowRun(ctx);
        } else if (scenario == DiagnosisScenario.DEAD_LETTER) {
            evaluateDeadLetter(ctx);
        } else if (scenario == DiagnosisScenario.FILE_PIPELINE) {
            evaluateFilePipeline(ctx);
        } else if (scenario == DiagnosisScenario.CONFIG_RELEASE_DIFF) {
            evaluateConfigReleaseDiff(ctx);
        } else if (scenario == DiagnosisScenario.DAILY_HANDOVER) {
            evaluateDailyHandover(ctx);
        } else if (scenario == DiagnosisScenario.JOB_FAILED) {
            evaluateJobFailed(ctx);
        } else {
            evaluateJobStuck(ctx);
        }

        if (EmptyValues.isEmpty(ctx.findings)) {
            List<String> availableRefs = ctx.collectFirstNonUnauthorizedFactRefs();
            String findingId = ctx.addFinding(DiagnosisFindingCodes.INSUFFICIENT_EVIDENCE, availableRefs, false);
            ctx.addCheck(DiagnosisCheckCodes.COLLECT_MISSING_DIAGNOSIS_FACTS, List.of(findingId), true);
        }

        return ctx.toOutcome();
    }

    private void evaluateSnapshotAnomalies(EvaluationContext ctx) {
        List<String> conflictRefs = new ArrayList<>();
        List<String> staleRefs = new ArrayList<>();
        for (EvidenceFact fact : ctx.allFacts) {
            if (fact.availability() == FactAvailability.UNAUTHORIZED) {
                continue;
            }
            if (fact.availability() == FactAvailability.CONFLICT) {
                conflictRefs.add(fact.id());
            } else if (ctx.isExpiredOrStale(fact)) {
                staleRefs.add(fact.id());
            }
        }
        if (EmptyValues.isNotEmpty(conflictRefs)) {
            String findingId = ctx.addFinding(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED, conflictRefs, true);
            ctx.addCheck(DiagnosisCheckCodes.REFRESH_STALE_OR_CONFLICTED_SNAPSHOT, List.of(findingId), true);
            ctx.markConflict();
        }
        if (EmptyValues.isNotEmpty(staleRefs)) {
            String findingId = ctx.addFinding(DiagnosisFindingCodes.STALE_EVIDENCE_DETECTED, staleRefs, false);
            ctx.addCheck(DiagnosisCheckCodes.REFRESH_STALE_OR_CONFLICTED_SNAPSHOT, List.of(findingId), true);
        }
    }

    private void evaluateJobFailed(EvaluationContext ctx) {
        if (evaluateNewerAttemptGuard(ctx)) {
            return;
        }
        EvidenceFact statusFact = ctx.fact(DiagnosisFactCodes.INSTANCE_STATUS);
        if (ctx.isUsableKnown(statusFact) && !isFailedStatus(statusFact.value())) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.INSTANCE_NOT_IN_FAILED_STATUS, List.of(statusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_CURRENT_INSTANCE_STATUS, List.of(findingId, statusFact.id()), true);
            return;
        }

        evaluateFailureClass(ctx);
        evaluateFailureDetails(ctx);
    }

    private void evaluateFailureClass(EvaluationContext ctx) {
        EvidenceFact failureClassFact = ctx.fact(DiagnosisFactCodes.FAILURE_CLASS);
        if (!ctx.isUsableKnown(failureClassFact)) {
            List<String> refs = ctx.nonUnauthorizedRefList(failureClassFact);
            String findingId = ctx.addFinding(DiagnosisFindingCodes.FAILURE_CLASS_UNAVAILABLE, refs, false);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS, List.of(findingId), true);
            return;
        }

        String normalized = failureClassFact.value().trim().toUpperCase(Locale.ROOT);
        String refId = failureClassFact.id();
        switch (normalized) {
            case "INFRASTRUCTURE" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_INFRASTRUCTURE,
                        refId,
                        DiagnosisCheckCodes.CHECK_DOWNSTREAM_INFRA_HEALTH,
                        false);
            case "DATA_QUALITY" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_DATA_QUALITY,
                        refId,
                        DiagnosisCheckCodes.INSPECT_DATA_QUALITY_VIOLATIONS,
                        true);
            case "BUSINESS_RULE" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_BUSINESS_RULE,
                        refId,
                        DiagnosisCheckCodes.INSPECT_BUSINESS_RULE_REJECTION,
                        true);
            case "CONFIG" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_CONFIG,
                        refId,
                        DiagnosisCheckCodes.VERIFY_JOB_AND_CHANNEL_CONFIG,
                        true);
            case "UPSTREAM_DELAY" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_UPSTREAM_DELAY,
                        refId,
                        DiagnosisCheckCodes.CHECK_UPSTREAM_DEPENDENCIES,
                        true);
            case "TIMEOUT" ->
                addFailureClassChecks(
                        ctx,
                        DiagnosisFindingCodes.FAILURE_CLASS_TIMEOUT,
                        refId,
                        DiagnosisCheckCodes.CHECK_TIMEOUT_AND_WORKER_HEALTH,
                        true);
            case "UNKNOWN" -> {
                String findingId =
                        ctx.addFinding(DiagnosisFindingCodes.FAILURE_CLASS_EXPLICIT_UNKNOWN, List.of(refId), true);
                ctx.addCheck(DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS, List.of(findingId, refId), true);
            }
            default -> {
                String findingId =
                        ctx.addFinding(DiagnosisFindingCodes.FAILURE_CLASS_UNRECOGNIZED, List.of(refId), false);
                ctx.addCheck(DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS, List.of(findingId, refId), true);
            }
        }
    }

    private void addFailureClassChecks(
            EvaluationContext ctx,
            String findingCode,
            String factId,
            String primaryCheckCode,
            boolean primaryMandatory) {
        String findingId = ctx.addFinding(findingCode, List.of(factId), true);
        List<String> refs = List.of(findingId, factId);
        ctx.addCheck(primaryCheckCode, refs, primaryMandatory);
        ctx.addCheck(DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS, refs, !primaryMandatory);
    }

    private void evaluateFailureDetails(EvaluationContext ctx) {
        EvidenceFact errorCodeFact = ctx.fact(DiagnosisFactCodes.ERROR_CODE);
        if (ctx.isUsableKnown(errorCodeFact)) {
            ctx.addFinding(DiagnosisFindingCodes.ERROR_CODE_RECORDED, List.of(errorCodeFact.id()), true);
        }

        EvidenceFact failedStepFact = ctx.fact(DiagnosisFactCodes.FAILED_STEP_CODE);
        if (ctx.isUsableKnown(failedStepFact)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FAILED_STEP_IDENTIFIED, List.of(failedStepFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_FAILED_STEP_CONTEXT, List.of(findingId, failedStepFact.id()), false);
        }

        EvidenceFact failedTaskFact = ctx.fact(DiagnosisFactCodes.FAILED_TASK_COUNT);
        Long failedTasks = ctx.parseLong(failedTaskFact);
        if (failedTasks != null && failedTasks > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FAILED_TASKS_PRESENT, List.of(failedTaskFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FAILED_TASKS, List.of(findingId, failedTaskFact.id()), false);
        }

        EvidenceFact attemptFact = ctx.fact(DiagnosisFactCodes.CURRENT_ATTEMPT_NO);
        Long attemptNo = ctx.parseLong(attemptFact);
        if (attemptNo != null && attemptNo > 1L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.REPEATED_ATTEMPT_FAILURE, List.of(attemptFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.COMPARE_ATTEMPT_HISTORY, List.of(findingId, attemptFact.id()), false);
        }

        EvidenceFact outboxFailedFact = ctx.fact(DiagnosisFactCodes.OUTBOX_FAILED_COUNT);
        Long outboxFailed = ctx.parseLong(outboxFailedFact);
        if (outboxFailed != null && outboxFailed > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.OUTBOX_DELIVERY_FAILED, List.of(outboxFailedFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_OUTBOX_DELIVERY_STATUS, List.of(findingId, outboxFailedFact.id()), false);
        }
    }

    private void evaluateJobStuck(EvaluationContext ctx) {
        if (evaluateNewerAttemptGuard(ctx)) {
            return;
        }
        if (evaluateTerminalStatusForStuck(ctx)) {
            return;
        }
        evaluateUpstreamUnmet(ctx);
        evaluateWorkerRouting(ctx);
        evaluateExpiredLeases(ctx);
        evaluateOutboxStatus(ctx);
        evaluateTaskCounts(ctx);
    }

    private boolean evaluateNewerAttemptGuard(EvaluationContext ctx) {
        EvidenceFact newerAttemptFact = ctx.fact(DiagnosisFactCodes.HAS_NEWER_ATTEMPT);
        Boolean hasNewer = ctx.parseBoolean(newerAttemptFact);
        if (!Boolean.TRUE.equals(hasNewer)) {
            return false;
        }
        List<String> refs = new ArrayList<>();
        refs.add(newerAttemptFact.id());
        EvidenceFact attemptNoFact = ctx.fact(DiagnosisFactCodes.CURRENT_ATTEMPT_NO);
        if (ctx.isUsableKnown(attemptNoFact)) {
            refs.add(attemptNoFact.id());
        }
        String findingId = ctx.addFinding(DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS, refs, true);
        ctx.addCheck(DiagnosisCheckCodes.INSPECT_LATEST_ATTEMPT, List.of(findingId, newerAttemptFact.id()), true);
        return true;
    }

    private boolean evaluateTerminalStatusForStuck(EvaluationContext ctx) {
        EvidenceFact statusFact = ctx.fact(DiagnosisFactCodes.INSTANCE_STATUS);
        if (!ctx.isUsableKnown(statusFact)) {
            return false;
        }
        String normalizedStatus = statusFact.value().trim().toUpperCase(Locale.ROOT);
        if (!TERMINAL_STATUSES.contains(normalizedStatus)) {
            return false;
        }

        EvidenceFact readyFact = ctx.fact(DiagnosisFactCodes.READY_TASK_COUNT);
        EvidenceFact runningFact = ctx.fact(DiagnosisFactCodes.RUNNING_TASK_COUNT);
        Long readyCount = ctx.parseLong(readyFact);
        Long runningCount = ctx.parseLong(runningFact);

        List<String> refs = new ArrayList<>();
        refs.add(statusFact.id());
        boolean hasActiveChildren = false;
        if (readyCount != null && readyCount > 0L) {
            refs.add(readyFact.id());
            hasActiveChildren = true;
        }
        if (runningCount != null && runningCount > 0L) {
            refs.add(runningFact.id());
            hasActiveChildren = true;
        }

        if (hasActiveChildren) {
            String findingId = ctx.addFinding(DiagnosisFindingCodes.TERMINAL_INSTANCE_HAS_ACTIVE_CHILDREN, refs, true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_TERMINAL_ACTIVE_CHILDREN, List.of(findingId, statusFact.id()), true);
            return false;
        }

        String findingId =
                ctx.addFinding(DiagnosisFindingCodes.INSTANCE_ALREADY_TERMINAL, List.of(statusFact.id()), true);
        ctx.addCheck(DiagnosisCheckCodes.VERIFY_CURRENT_INSTANCE_STATUS, List.of(findingId, statusFact.id()), true);
        return true;
    }

    private void evaluateUpstreamUnmet(EvaluationContext ctx) {
        EvidenceFact upstreamFact = ctx.fact(DiagnosisFactCodes.UPSTREAM_UNMET_COUNT);
        Long unmet = ctx.parseLong(upstreamFact);
        if (unmet != null && unmet > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.UPSTREAM_DEPENDENCY_UNMET, List.of(upstreamFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_UPSTREAM_DEPENDENCIES, List.of(findingId, upstreamFact.id()), true);
        }
    }

    private void evaluateWorkerRouting(EvaluationContext ctx) {
        EvidenceFact targetGroupFact = ctx.fact(DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS);
        if (targetGroupFact == null || targetGroupFact.availability() == FactAvailability.UNAUTHORIZED) {
            return;
        }
        Long targetOnline = ctx.parseLong(targetGroupFact);
        if (targetOnline == null) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.WORKER_AVAILABILITY_UNVERIFIED, List.of(targetGroupFact.id()), false);
            ctx.addCheck(
                    DiagnosisCheckCodes.VERIFY_WORKER_REGISTRY_STATUS, List.of(findingId, targetGroupFact.id()), true);
            return;
        }
        if (targetOnline > 0L) {
            return;
        }

        String noGroupFindingId =
                ctx.addFinding(DiagnosisFindingCodes.NO_ONLINE_WORKER_FOR_GROUP, List.of(targetGroupFact.id()), true);
        EvidenceFact sharedPoolFact = ctx.fact(DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS);
        Long sharedOnline = ctx.parseLong(sharedPoolFact);

        if (sharedOnline != null && sharedOnline > 0L) {
            String sharedFindingId = ctx.addFinding(
                    DiagnosisFindingCodes.SHARED_POOL_FALLBACK_AVAILABLE, List.of(sharedPoolFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_SHARED_POOL_ROUTING,
                    List.of(sharedFindingId, sharedPoolFact.id()),
                    false);
        } else if (sharedOnline != null && sharedOnline == 0L) {
            String noEligibleId = ctx.addFinding(
                    DiagnosisFindingCodes.NO_ELIGIBLE_WORKER_CONFIRMED,
                    List.of(targetGroupFact.id(), sharedPoolFact.id()),
                    true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_WORKER_GROUP_CAPACITY,
                    List.of(noEligibleId, targetGroupFact.id(), sharedPoolFact.id()),
                    true);
        } else {
            List<String> unverifiedRefs = ctx.nonUnauthorizedRefList(sharedPoolFact);
            if (EmptyValues.isEmpty(unverifiedRefs)) {
                unverifiedRefs = List.of(targetGroupFact.id());
            }
            ctx.addFinding(DiagnosisFindingCodes.SHARED_POOL_FALLBACK_UNVERIFIED, unverifiedRefs, false);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_ELIGIBLE_ROUTES, List.of(noGroupFindingId, targetGroupFact.id()), true);
        }
    }

    private void evaluateExpiredLeases(EvaluationContext ctx) {
        EvidenceFact expiredLeaseFact = ctx.fact(DiagnosisFactCodes.EXPIRED_LEASE_COUNT);
        Long expiredLeases = ctx.parseLong(expiredLeaseFact);
        if (expiredLeases != null && expiredLeases > 0L) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.EXPIRED_TASK_LEASES_DETECTED, List.of(expiredLeaseFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_EXPIRED_TASK_LEASES, List.of(findingId, expiredLeaseFact.id()), true);
        }
    }

    private void evaluateOutboxStatus(EvaluationContext ctx) {
        EvidenceFact outboxFailedFact = ctx.fact(DiagnosisFactCodes.OUTBOX_FAILED_COUNT);
        Long outboxFailed = ctx.parseLong(outboxFailedFact);
        if (outboxFailed != null && outboxFailed > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.OUTBOX_DELIVERY_FAILED, List.of(outboxFailedFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_OUTBOX_DELIVERY_STATUS, List.of(findingId, outboxFailedFact.id()), true);
        }

        EvidenceFact outboxPendingFact = ctx.fact(DiagnosisFactCodes.OUTBOX_PENDING_COUNT);
        Long outboxPending = ctx.parseLong(outboxPendingFact);
        if (outboxPending != null && outboxPending > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.OUTBOX_PENDING_BACKLOG, List.of(outboxPendingFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_OUTBOX_BACKLOG, List.of(findingId, outboxPendingFact.id()), false);
        }
    }

    private void evaluateTaskCounts(EvaluationContext ctx) {
        EvidenceFact readyFact = ctx.fact(DiagnosisFactCodes.READY_TASK_COUNT);
        Long readyCount = ctx.parseLong(readyFact);
        if (readyCount != null && readyCount > 0L) {
            String findingId = ctx.addFinding(DiagnosisFindingCodes.READY_TASKS_WAITING, List.of(readyFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_READY_TASK_DISPATCH, List.of(findingId, readyFact.id()), false);
        }

        EvidenceFact runningFact = ctx.fact(DiagnosisFactCodes.RUNNING_TASK_COUNT);
        Long runningCount = ctx.parseLong(runningFact);
        EvidenceFact expiredLeaseFact = ctx.fact(DiagnosisFactCodes.EXPIRED_LEASE_COUNT);
        Long expiredLeases = ctx.parseLong(expiredLeaseFact);
        boolean hasExpiredLeases = expiredLeases != null && expiredLeases > 0L;
        if (runningCount != null && runningCount > 0L && !hasExpiredLeases) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.TASKS_CURRENTLY_RUNNING, List.of(runningFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_RUNNING_TASK_PROGRESS, List.of(findingId, runningFact.id()), false);
        }
    }

    private void evaluateWorkflowRun(EvaluationContext ctx) {
        EvidenceFact statusFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_RUN_STATUS);
        String runStatus =
                ctx.isUsableKnown(statusFact) ? statusFact.value().trim().toUpperCase(Locale.ROOT) : "";

        EvidenceFact failedCountFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT);
        Long failedCount = ctx.parseLong(failedCountFact);
        EvidenceFact failedNodeCodeFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE);
        EvidenceFact failedErrorFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE);
        EvidenceFact waitingCountFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT);
        Long waitingCount = ctx.parseLong(waitingCountFact);
        EvidenceFact runningCountFact = ctx.fact(DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT);
        Long runningCount = ctx.parseLong(runningCountFact);

        boolean runFailed =
                "FAILED".equals(runStatus) || "PARTIAL_FAILED".equals(runStatus) || "TIMEOUT".equals(runStatus);
        if (runFailed) {
            String failedFindingId =
                    ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_RUN_FAILED, List.of(statusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_WORKFLOW_FAILED_NODES, List.of(failedFindingId, statusFact.id()), true);
        }

        if (failedCount != null && failedCount > 0L) {
            List<String> refs = ctx.isUsableKnown(failedNodeCodeFact)
                    ? List.of(failedCountFact.id(), failedNodeCodeFact.id())
                    : List.of(failedCountFact.id());
            String nodesFindingId = ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_FAILED_NODES_PRESENT, refs, true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_WORKFLOW_FAILED_NODES, List.of(nodesFindingId), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_WORKFLOW_NODE_JOB_INSTANCE, List.of(nodesFindingId), false);
        }

        if (ctx.isUsableKnown(failedErrorFact)) {
            String errFindingId = ctx.addFinding(
                    DiagnosisFindingCodes.WORKFLOW_NODE_ERROR_CODE_RECORDED, List.of(failedErrorFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_WORKFLOW_NODE_JOB_INSTANCE,
                    List.of(errFindingId, failedErrorFact.id()),
                    false);
        }

        if ("PAUSED".equals(runStatus)) {
            String pausedFindingId =
                    ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_RUN_PAUSED, List.of(statusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_WORKFLOW_PAUSE_OR_GATE, List.of(pausedFindingId, statusFact.id()), true);
        }

        if (waitingCount != null && waitingCount > 0L) {
            String waitingFindingId =
                    ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_NODES_WAITING, List.of(waitingCountFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_WORKFLOW_PAUSE_OR_GATE,
                    List.of(waitingFindingId, waitingCountFact.id()),
                    !"PAUSED".equals(runStatus) && !runFailed);
        }

        if (runningCount != null && runningCount > 0L) {
            String runningFindingId =
                    ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_NODES_RUNNING, List.of(runningCountFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_WORKFLOW_RUNNING_NODES,
                    List.of(runningFindingId, runningCountFact.id()),
                    false);
        }

        boolean nonFailedTerminal =
                "SUCCESS".equals(runStatus) || "CANCELLED".equals(runStatus) || "TERMINATED".equals(runStatus);
        if (nonFailedTerminal) {
            String terminalFindingId =
                    ctx.addFinding(DiagnosisFindingCodes.WORKFLOW_RUN_ALREADY_TERMINAL, List.of(statusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.VERIFY_WORKFLOW_RUN_STATUS, List.of(terminalFindingId, statusFact.id()), true);
        }
    }

    private void evaluateDeadLetter(EvaluationContext ctx) {
        EvidenceFact replayStatusFact = ctx.fact(DiagnosisFactCodes.DLQ_REPLAY_STATUS);
        String replayStatus = ctx.isUsableKnown(replayStatusFact)
                ? replayStatusFact.value().trim().toUpperCase(Locale.ROOT)
                : "";
        EvidenceFact replayCountFact = ctx.fact(DiagnosisFactCodes.DLQ_REPLAY_COUNT);
        Long replayCount = ctx.parseLong(replayCountFact);

        if ("GIVE_UP".equals(replayStatus) || "FAILED".equals(replayStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DLQ_REPLAY_GIVE_UP, List.of(replayStatusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION, List.of(findingId, replayStatusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PREREQUISITES,
                    List.of(findingId, replayStatusFact.id()),
                    false);
        } else if ("PENDING".equals(replayStatus) || "NEW".equals(replayStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DLQ_PENDING_REPLAY, List.of(replayStatusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PREREQUISITES,
                    List.of(findingId, replayStatusFact.id()),
                    true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION, List.of(findingId, replayStatusFact.id()), false);
        } else if ("REPLAYING".equals(replayStatus) || "RUNNING".equals(replayStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DLQ_REPLAY_IN_PROGRESS, List.of(replayStatusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PROGRESS, List.of(findingId, replayStatusFact.id()), true);
        } else if ("SUCCESS".equals(replayStatus) || "REPLAYED".equals(replayStatus)) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.DLQ_REPLAY_ALREADY_SUCCEEDED, List.of(replayStatusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_DLQ_REPLAY_STATUS, List.of(findingId, replayStatusFact.id()), true);
        }

        if (replayCount != null && replayCount >= 2L) {
            String repeatId = ctx.addFinding(
                    DiagnosisFindingCodes.DLQ_REPEATED_REPLAY_ATTEMPTS, List.of(replayCountFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION, List.of(repeatId, replayCountFact.id()), false);
        }
    }

    private void evaluateFilePipeline(EvaluationContext ctx) {
        EvidenceFact fileStatusFact = ctx.fact(DiagnosisFactCodes.FILE_STATUS);
        String fileStatus = ctx.isUsableKnown(fileStatusFact)
                ? fileStatusFact.value().trim().toUpperCase(Locale.ROOT)
                : "";
        EvidenceFact checksumFact = ctx.fact(DiagnosisFactCodes.FILE_CHECKSUM_STATUS);
        String checksumStatus =
                ctx.isUsableKnown(checksumFact) ? checksumFact.value().trim().toUpperCase(Locale.ROOT) : "";
        EvidenceFact dqCountFact = ctx.fact(DiagnosisFactCodes.FILE_DQ_REJECTED_COUNT);
        Long dqRejected = ctx.parseLong(dqCountFact);

        if ("MISMATCH".equals(checksumStatus) || "FAILED".equals(checksumStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_CHECKSUM_MISMATCH, List.of(checksumFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.VERIFY_FILE_CHECKSUM_AND_ARRIVAL, List.of(findingId, checksumFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FILE_PIPELINE_LOGS, List.of(findingId, checksumFact.id()), false);
        }

        if (dqRejected != null && dqRejected > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_DQ_VIOLATIONS_PRESENT, List.of(dqCountFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FILE_DQ_VIOLATIONS, List.of(findingId, dqCountFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FILE_PIPELINE_LOGS, List.of(findingId, dqCountFact.id()), false);
        }

        if ("QUARANTINED".equals(fileStatus) || "REJECTED".equals(fileStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_QUARANTINED, List.of(fileStatusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FILE_DQ_VIOLATIONS, List.of(findingId, fileStatusFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.VERIFY_FILE_CHECKSUM_AND_ARRIVAL,
                    List.of(findingId, fileStatusFact.id()),
                    false);
        } else if ("FAILED".equals(fileStatus) || "ERROR".equals(fileStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_PIPELINE_FAILED, List.of(fileStatusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_FILE_PIPELINE_LOGS, List.of(findingId, fileStatusFact.id()), true);
        } else if ("RECEIVED".equals(fileStatus)
                || "VALIDATING".equals(fileStatus)
                || "PROCESSING".equals(fileStatus)
                || "PARSING".equals(fileStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_STILL_PROCESSING, List.of(fileStatusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_FILE_RECORD_STATUS, List.of(findingId, fileStatusFact.id()), true);
        } else if (EmptyValues.hasText(fileStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.FILE_STILL_PROCESSING, List.of(fileStatusFact.id()), false);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_FILE_RECORD_STATUS, List.of(findingId, fileStatusFact.id()), true);
        }
    }

    private void evaluateConfigReleaseDiff(EvaluationContext ctx) {
        EvidenceFact dryRunFact = ctx.fact(DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED);
        Boolean dryRunPassed = ctx.parseBoolean(dryRunFact);
        if (Boolean.FALSE.equals(dryRunPassed)) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.CONFIG_DRY_RUN_VALIDATION_FAILED, List.of(dryRunFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.INSPECT_CONFIG_DRY_RUN_VALIDATION, List.of(findingId, dryRunFact.id()), true);
        }

        EvidenceFact restartFact = ctx.fact(DiagnosisFactCodes.CONFIG_RESTART_REQUIRED);
        Boolean restartRequired = ctx.parseBoolean(restartFact);
        if (Boolean.TRUE.equals(restartRequired)) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.CONFIG_RESTART_WINDOW_REQUIRED, List.of(restartFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_CONFIG_RESTART_WINDOW, List.of(findingId, restartFact.id()), true);
        }

        EvidenceFact grayScopeFact = ctx.fact(DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED);
        Boolean grayScopeChanged = ctx.parseBoolean(grayScopeFact);
        if (Boolean.TRUE.equals(grayScopeChanged)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.CONFIG_GRAY_SCOPE_CHANGED, List.of(grayScopeFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.REVIEW_CONFIG_GRAY_SCOPE, List.of(findingId, grayScopeFact.id()), false);
        }

        EvidenceFact payloadFact = ctx.fact(DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED);
        Boolean payloadChanged = ctx.parseBoolean(payloadFact);
        if (Boolean.TRUE.equals(payloadChanged)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.CONFIG_PAYLOAD_MODIFIED, List.of(payloadFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.REVIEW_CONFIG_PAYLOAD_DIFF, List.of(findingId, payloadFact.id()), false);
        }

        EvidenceFact confirmFact = ctx.fact(DiagnosisFactCodes.CONFIG_APPLY_CONFIRMATION_STATUS);
        String confirmStatus =
                ctx.isUsableKnown(confirmFact) ? confirmFact.value().trim().toUpperCase(Locale.ROOT) : "";
        if ("PENDING".equals(confirmStatus) || "FAILED".equals(confirmStatus) || "UNCONFIRMED".equals(confirmStatus)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.CONFIG_APPLY_UNCONFIRMED, List.of(confirmFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.VERIFY_CONFIG_APPLY_CONFIRMATION, List.of(findingId, confirmFact.id()), false);
        }

        EvidenceFact statusFact = ctx.fact(DiagnosisFactCodes.CONFIG_RELEASE_STATUS);
        if (EmptyValues.isEmpty(ctx.findings) && ctx.isUsableKnown(statusFact)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.CONFIG_READY_FOR_REVIEW, List.of(statusFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_CONFIG_RELEASE_VERSION, List.of(findingId, statusFact.id()), true);
        }
    }

    private void evaluateDailyHandover(EvaluationContext ctx) {
        EvidenceFact criticalFact = ctx.fact(DiagnosisFactCodes.DAILY_CRITICAL_ALERTS);
        Long criticalAlerts = ctx.parseLong(criticalFact);
        if (criticalAlerts != null && criticalAlerts > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DAILY_CRITICAL_ALERTS_OPEN, List.of(criticalFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.TRIAGE_DAILY_CRITICAL_ALERTS, List.of(findingId, criticalFact.id()), true);
        }

        EvidenceFact failedJobsFact = ctx.fact(DiagnosisFactCodes.DAILY_FAILED_JOBS);
        Long failedJobs = ctx.parseLong(failedJobsFact);
        if (failedJobs != null && failedJobs > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DAILY_FAILED_JOBS_PRESENT, List.of(failedJobsFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.INSPECT_DAILY_FAILED_JOBS, List.of(findingId, failedJobsFact.id()), true);
        }

        EvidenceFact slaFact = ctx.fact(DiagnosisFactCodes.DAILY_SLA_BREACHES);
        Long slaBreaches = ctx.parseLong(slaFact);
        if (slaBreaches != null && slaBreaches > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DAILY_SLA_BREACHES_PRESENT, List.of(slaFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.VERIFY_DAILY_SLA_DEADLINES, List.of(findingId, slaFact.id()), true);
        }

        EvidenceFact uncoveredFact = ctx.fact(DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS);
        Long uncovered = ctx.parseLong(uncoveredFact);
        if (uncovered != null && uncovered > 0L) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.DAILY_UNCOVERED_DEFINITIONS_PRESENT, List.of(uncoveredFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_DAILY_UNCOVERED_SCHEDULE, List.of(findingId, uncoveredFact.id()), false);
        }

        EvidenceFact outboxFact = ctx.fact(DiagnosisFactCodes.DAILY_OUTBOX_FAILURES);
        Long outboxFailures = ctx.parseLong(outboxFact);
        if (outboxFailures != null && outboxFailures > 0L) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DAILY_OUTBOX_FAILURES_PRESENT, List.of(outboxFact.id()), true);
            ctx.addCheck(DiagnosisCheckCodes.CHECK_DAILY_OUTBOX_FAILURES, List.of(findingId, outboxFact.id()), false);
        }

        EvidenceFact approvalFact = ctx.fact(DiagnosisFactCodes.DAILY_PENDING_APPROVALS);
        Long pendingApprovals = ctx.parseLong(approvalFact);
        if (pendingApprovals != null && pendingApprovals > 0L) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.DAILY_PENDING_APPROVALS_PRESENT, List.of(approvalFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.REVIEW_DAILY_PENDING_APPROVALS, List.of(findingId, approvalFact.id()), false);
        }

        EvidenceFact offlineWorkersFact = ctx.fact(DiagnosisFactCodes.DAILY_OFFLINE_WORKERS);
        Long offlineWorkers = ctx.parseLong(offlineWorkersFact);
        if (offlineWorkers != null && offlineWorkers > 0L) {
            String findingId = ctx.addFinding(
                    DiagnosisFindingCodes.DAILY_OFFLINE_WORKERS_PRESENT, List.of(offlineWorkersFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CHECK_DAILY_WORKER_AVAILABILITY,
                    List.of(findingId, offlineWorkersFact.id()),
                    false);
        }

        EvidenceFact scheduledFact = ctx.fact(DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS);
        if (EmptyValues.isEmpty(ctx.findings) && ctx.isUsableKnown(scheduledFact)) {
            String findingId =
                    ctx.addFinding(DiagnosisFindingCodes.DAILY_HANDOVER_NOMINAL, List.of(scheduledFact.id()), true);
            ctx.addCheck(
                    DiagnosisCheckCodes.CONFIRM_DAILY_HANDOVER_SUMMARY, List.of(findingId, scheduledFact.id()), true);
        }
    }

    private static final class EvaluationContext {

        private final List<EvidenceFact> allFacts;
        private final Map<String, EvidenceFact> factsByCode;
        private final Instant now;
        private final List<EvidenceFinding> findings = new ArrayList<>();
        private final Map<String, PendingCheck> checksByCode = new LinkedHashMap<>();
        private boolean conflictDetected;

        private EvaluationContext(List<EvidenceFact> facts, Instant now) {
            this.allFacts = facts;
            this.now = now;
            this.factsByCode = new LinkedHashMap<>();
            for (EvidenceFact fact : facts) {
                this.factsByCode.putIfAbsent(fact.code(), fact);
            }
        }

        private EvidenceFact fact(String code) {
            return factsByCode.get(code);
        }

        private boolean isExpiredOrStale(EvidenceFact fact) {
            return fact.availability() == FactAvailability.STALE || (fact.isKnown() && fact.isExpiredAt(now));
        }

        private boolean isUsableKnown(EvidenceFact fact) {
            return fact != null && fact.isKnown() && !fact.isExpiredAt(now) && EmptyValues.hasText(fact.value());
        }

        private Long parseLong(EvidenceFact fact) {
            if (!isUsableKnown(fact)) {
                return null;
            }
            try {
                return Long.parseLong(fact.value().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private Boolean parseBoolean(EvidenceFact fact) {
            if (!isUsableKnown(fact)) {
                return null;
            }
            String trimmed = fact.value().trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return Boolean.FALSE;
            }
            return null;
        }

        private List<String> nonUnauthorizedRefList(EvidenceFact fact) {
            if (fact == null || fact.availability() == FactAvailability.UNAUTHORIZED) {
                return List.of();
            }
            return List.of(fact.id());
        }

        private List<String> collectFirstNonUnauthorizedFactRefs() {
            List<String> refs = new ArrayList<>();
            for (EvidenceFact fact : allFacts) {
                if (fact.availability() != FactAvailability.UNAUTHORIZED) {
                    refs.add(fact.id());
                }
            }
            return refs;
        }

        private void markConflict() {
            this.conflictDetected = true;
        }

        private boolean hasConflict() {
            return conflictDetected;
        }

        private String addFinding(String code, List<String> evidenceRefs, boolean confirmed) {
            String id = "F" + (findings.size() + 1);
            findings.add(new EvidenceFinding(id, code, evidenceRefs, confirmed));
            return id;
        }

        private void addCheck(String code, List<String> requiredRefs, boolean mandatory) {
            PendingCheck existing = checksByCode.get(code);
            if (existing == null) {
                checksByCode.put(code, new PendingCheck(code, requiredRefs, mandatory));
            } else {
                existing.merge(requiredRefs, mandatory);
            }
        }

        private RuleEvaluationOutcome toOutcome() {
            List<AllowedCheck> checks = new ArrayList<>();
            int index = 1;
            for (PendingCheck pending : checksByCode.values()) {
                checks.add(new AllowedCheck(
                        "C" + index, pending.code, new ArrayList<>(pending.requiredRefs), pending.mandatory));
                index++;
            }
            return new RuleEvaluationOutcome(findings, checks);
        }
    }

    private static final class PendingCheck {

        private final String code;
        private final Set<String> requiredRefs;
        private boolean mandatory;

        private PendingCheck(String code, List<String> requiredRefs, boolean mandatory) {
            this.code = code;
            this.requiredRefs = new LinkedHashSet<>(requiredRefs);
            this.mandatory = mandatory;
        }

        private void merge(List<String> extraRefs, boolean extraMandatory) {
            this.requiredRefs.addAll(extraRefs);
            if (extraMandatory) {
                this.mandatory = true;
            }
        }
    }
}
