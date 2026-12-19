package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisValidationResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.KnowledgeApplicabilityEntry;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;

/**
 * 诊断 Harness 标准六步编排骨架实现。
 *
 * <p>严格遵循以下执行顺序：
 *
 * <ol>
 *   <li>入口与对象级授权（拒绝时统一不可用反馈，零模型调用）。
 *   <li>固定场景只读取数与尝试一致性校验（冲突时直接展示模板，零模型调用）。
 *   <li>纯 Java 确定性规则评估与本地知识匹配。
 *   <li>单候选/未请求排序/门控拒绝时跳过模型，直接返回服务端模板。
 *   <li>构造最小脱敏投影并最多调用一次 {@link DiagnosisRankingPort}。
 *   <li>先校验后展示：复核引用、前提、快照时效与主体权限，任何失败均安全回退模板或丢弃过期结果。
 * </ol>
 */
public final class DefaultConsoleAiDiagnosisOrchestrator implements ConsoleAiDiagnosisOrchestrator {

    public static final String REASON_ATTEMPT_CONFLICT = "ATTEMPT_CONFLICT_REFRESH_REQUIRED";
    public static final String REASON_SNAPSHOT_EXPIRED = "SNAPSHOT_EXPIRED";
    public static final String REASON_MODEL_EMPTY_OR_UNAVAILABLE = "MODEL_RANKING_UNAVAILABLE";

    private final DiagnosisAuthorizationPort authorizationPort;
    private final DiagnosisFactCollector factCollector;
    private final DiagnosisRuleEvaluator ruleEvaluator;
    private final DiagnosisKnowledgeMatcher knowledgeMatcher;
    private final DiagnosisProjectionBuilder projectionBuilder;
    private final DiagnosisOutboundGate outboundGate;
    private final DiagnosisRankingPort rankingPort;
    private final DiagnosisRankingValidator rankingValidator;
    private final Clock clock;
    private final ConsoleAiDiagnosisMetrics metrics;
    private final ConsoleAiDiagnosisSnapshotRegistry snapshotRegistry;

    public DefaultConsoleAiDiagnosisOrchestrator(
            DiagnosisAuthorizationPort authorizationPort,
            DiagnosisFactCollector factCollector,
            DiagnosisRuleEvaluator ruleEvaluator,
            DiagnosisKnowledgeMatcher knowledgeMatcher,
            DiagnosisProjectionBuilder projectionBuilder,
            DiagnosisOutboundGate outboundGate,
            DiagnosisRankingPort rankingPort,
            DiagnosisRankingValidator rankingValidator,
            Clock clock) {
        this(
                authorizationPort,
                factCollector,
                ruleEvaluator,
                knowledgeMatcher,
                projectionBuilder,
                outboundGate,
                rankingPort,
                rankingValidator,
                clock,
                ConsoleAiDiagnosisMetrics.NOOP,
                ConsoleAiDiagnosisSnapshotRegistry.NOOP);
    }

    public DefaultConsoleAiDiagnosisOrchestrator(
            DiagnosisAuthorizationPort authorizationPort,
            DiagnosisFactCollector factCollector,
            DiagnosisRuleEvaluator ruleEvaluator,
            DiagnosisKnowledgeMatcher knowledgeMatcher,
            DiagnosisProjectionBuilder projectionBuilder,
            DiagnosisOutboundGate outboundGate,
            DiagnosisRankingPort rankingPort,
            DiagnosisRankingValidator rankingValidator,
            Clock clock,
            ConsoleAiDiagnosisMetrics metrics) {
        this(
                authorizationPort,
                factCollector,
                ruleEvaluator,
                knowledgeMatcher,
                projectionBuilder,
                outboundGate,
                rankingPort,
                rankingValidator,
                clock,
                metrics,
                ConsoleAiDiagnosisSnapshotRegistry.NOOP);
    }

    public DefaultConsoleAiDiagnosisOrchestrator(
            DiagnosisAuthorizationPort authorizationPort,
            DiagnosisFactCollector factCollector,
            DiagnosisRuleEvaluator ruleEvaluator,
            DiagnosisKnowledgeMatcher knowledgeMatcher,
            DiagnosisProjectionBuilder projectionBuilder,
            DiagnosisOutboundGate outboundGate,
            DiagnosisRankingPort rankingPort,
            DiagnosisRankingValidator rankingValidator,
            Clock clock,
            ConsoleAiDiagnosisMetrics metrics,
            ConsoleAiDiagnosisSnapshotRegistry snapshotRegistry) {
        this.authorizationPort = Objects.requireNonNull(authorizationPort, "authorizationPort must not be null");
        this.factCollector = Objects.requireNonNull(factCollector, "factCollector must not be null");
        this.ruleEvaluator = Objects.requireNonNull(ruleEvaluator, "ruleEvaluator must not be null");
        this.knowledgeMatcher = Objects.requireNonNull(knowledgeMatcher, "knowledgeMatcher must not be null");
        this.projectionBuilder = Objects.requireNonNull(projectionBuilder, "projectionBuilder must not be null");
        this.outboundGate = Objects.requireNonNull(outboundGate, "outboundGate must not be null");
        this.rankingPort = Objects.requireNonNull(rankingPort, "rankingPort must not be null");
        this.rankingValidator = Objects.requireNonNull(rankingValidator, "rankingValidator must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.metrics = metrics == null ? ConsoleAiDiagnosisMetrics.NOOP : metrics;
        this.snapshotRegistry = snapshotRegistry == null ? ConsoleAiDiagnosisSnapshotRegistry.NOOP : snapshotRegistry;
    }

    @Override
    public DiagnosisOutcome diagnoseFacts(DiagnosisRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        long startNanos = System.nanoTime();
        DiagnosisOutcome outcome = factsOutcome(collectBaseline(request));
        snapshotRegistry.recordOutcome(request.tenantId(), outcome);
        metrics.recordOutcome(request.scenario(), false, outcome, elapsedSince(startNanos));
        return outcome;
    }

    @Override
    public DiagnosisOutcome diagnoseWithOptionalRanking(DiagnosisRequest request, boolean rankingRequested) {
        Objects.requireNonNull(request, "request must not be null");
        if (!rankingRequested) {
            return diagnoseFacts(request);
        }
        long startNanos = System.nanoTime();
        DiagnosisOutcome outcome = rankedOutcome(request, collectBaseline(request));
        snapshotRegistry.recordOutcome(request.tenantId(), outcome);
        metrics.recordOutcome(request.scenario(), true, outcome, elapsedSince(startNanos));
        return outcome;
    }

    /**
     * 只读事实卡基线与排序路径共享的取数阶段：授权、取证、规则评估与知识匹配。
     *
     * <p>本方法不触发任何门控、模型调用或预算预留；终态（拒绝/尝试冲突）通过 {@link DiagnosisBaseline#terminalOutcome()} 提前返回。
     */
    private DiagnosisBaseline collectBaseline(DiagnosisRequest request) {
        DiagnosisAuthorizationDecision auth = authorizationPort.authorize(request);
        if (!auth.allowed()) {
            DiagnosisOutcome deniedOutcome = DiagnosisOutcome.unavailable(auth.denialCode());
            return DiagnosisBaseline.terminal(deniedOutcome);
        }

        DiagnosisFactCollectionResult collected = factCollector.collect(request, auth.allowedFieldScopes());
        Instant evaluationTime = Instant.now(clock);
        DiagnosisRuleEvaluator.RuleEvaluationOutcome evaluated =
                ruleEvaluator.evaluate(request.scenario(), collected.facts(), evaluationTime);
        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                request.scenario(),
                collected.snapshotRef(),
                collected.collectedAt(),
                collected.validUntil(),
                collected.facts(),
                evaluated.findings(),
                evaluated.allowedChecks());

        List<String> matchedKnowledgeRefs = knowledgeMatcher.match(request.scenario(), snapshot.findings()).stream()
                .map(KnowledgeApplicabilityEntry::entryId)
                .toList();

        if (collected.attemptConflict()) {
            DiagnosisOutcome conflictOutcome = new DiagnosisOutcome(
                    snapshot, matchedKnowledgeRefs, snapshot.allowedChecks(), true, REASON_ATTEMPT_CONFLICT, false);
            return DiagnosisBaseline.terminal(conflictOutcome);
        }
        return new DiagnosisBaseline(snapshot, matchedKnowledgeRefs, null);
    }

    private static DiagnosisOutcome factsOutcome(DiagnosisBaseline baseline) {
        if (baseline.terminalOutcome() != null) {
            return baseline.terminalOutcome();
        }
        EvidenceSnapshot snapshot = baseline.snapshot();
        return new DiagnosisOutcome(
                snapshot, baseline.matchedKnowledgeRefs(), snapshot.allowedChecks(), false, null, false);
    }

    private DiagnosisOutcome rankedOutcome(DiagnosisRequest request, DiagnosisBaseline baseline) {
        if (baseline.terminalOutcome() != null) {
            return baseline.terminalOutcome();
        }

        EvidenceSnapshot snapshot = baseline.snapshot();
        List<String> matchedKnowledgeRefs = baseline.matchedKnowledgeRefs();
        if (countOptionalChecks(snapshot.allowedChecks()) <= 1) {
            return new DiagnosisOutcome(snapshot, matchedKnowledgeRefs, snapshot.allowedChecks(), false, null, false);
        }

        RedactedDiagnosisProjection projection = projectionBuilder.build(snapshot, matchedKnowledgeRefs);
        DiagnosisOutboundGate.OutboundGateDecision gate = outboundGate.acquire(request, projection.toString());
        if (!gate.permitted()) {
            return new DiagnosisOutcome(
                    snapshot, matchedKnowledgeRefs, snapshot.allowedChecks(), true, gate.reasonCode(), false);
        }

        Optional<ModelRankingResult> rawRanking;
        boolean modelActuallyInvoked = false;
        try (DiagnosisOutboundGate.OutboundPermit permit = gate.permit()) {
            try {
                DiagnosisRankingPort.RankingInvocationOutcome invocation = rankingPort.rankWithOutcome(projection);
                if (invocation == null) {
                    Optional<ModelRankingResult> fallbackResult = rankingPort.rank(projection);
                    invocation = DiagnosisRankingPort.RankingInvocationOutcome.invoked(fallbackResult);
                }
                modelActuallyInvoked = invocation.modelInvoked();
                rawRanking = invocation.result();
                if (modelActuallyInvoked) {
                    permit.markModelInvoked();
                    if (rawRanking.isPresent()) {
                        ModelRankingResult.RankingUsage usage = rawRanking.get().usage();
                        if (usage != null) {
                            permit.recordSuccess(usage.provider(), usage.promptTokens(), usage.completionTokens());
                        } else {
                            permit.recordSuccess();
                        }
                    } else {
                        permit.recordFailure();
                    }
                }
            } catch (RuntimeException exception) {
                modelActuallyInvoked = true;
                permit.markModelInvoked();
                permit.recordFailure();
                rawRanking = Optional.empty();
            }
        }

        DiagnosisAuthorizationDecision recheckAuth = authorizationPort.authorize(request);
        if (!recheckAuth.allowed()) {
            return DiagnosisOutcome.unavailable(recheckAuth.denialCode());
        }

        Instant completionTime = Instant.now(clock);
        if (snapshot.isExpiredAt(completionTime)) {
            return DiagnosisOutcome.unavailable(REASON_SNAPSHOT_EXPIRED);
        }

        if (rawRanking.isEmpty()) { // empty-check: allow - Optional absence check
            return new DiagnosisOutcome(
                    snapshot,
                    matchedKnowledgeRefs,
                    snapshot.allowedChecks(),
                    true,
                    REASON_MODEL_EMPTY_OR_UNAVAILABLE,
                    modelActuallyInvoked);
        }

        DiagnosisValidationResult validation = rankingValidator.validate(snapshot, rawRanking.get());
        if (!validation.valid()) {
            return new DiagnosisOutcome(
                    snapshot, matchedKnowledgeRefs, snapshot.allowedChecks(), true, validation.rejectionCode(), true);
        }

        return new DiagnosisOutcome(snapshot, matchedKnowledgeRefs, validation.acceptedChecks(), false, null, true);
    }

    private static long countOptionalChecks(List<AllowedCheck> checks) {
        return checks.stream().filter(check -> !check.mandatory()).count();
    }

    private static Duration elapsedSince(long startNanos) {
        long elapsedNanos = Math.max(0L, System.nanoTime() - startNanos);
        return Duration.ofNanos(elapsedNanos);
    }

    /**
     * 事实卡基线与终态结果。
     *
     * <p>{@code terminalOutcome} 非空表示无需继续处理（授权拒绝或尝试冲突）；排序路径只允许在空终态上继续。
     */
    private record DiagnosisBaseline(
            EvidenceSnapshot snapshot, List<String> matchedKnowledgeRefs, DiagnosisOutcome terminalOutcome) {

        private static DiagnosisBaseline terminal(DiagnosisOutcome outcome) {
            return new DiagnosisBaseline(null, List.of(), outcome);
        }
    }
}
