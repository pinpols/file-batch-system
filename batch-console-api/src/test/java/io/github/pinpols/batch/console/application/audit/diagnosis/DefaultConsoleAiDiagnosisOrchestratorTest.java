package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DefaultDiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;

@DisplayName("诊断编排骨架测试: 授权拦截、单候选跳过模型、合法排序与伪造引用降级")
class DefaultConsoleAiDiagnosisOrchestratorTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("无权限或跨租户请求直接返回统一不可用, 零取数且零模型调用")
    void shouldReturnUnavailableWithoutFactOrModelCalls_whenUnauthorized() {
        AtomicInteger collectCalls = new AtomicInteger();
        AtomicInteger rankCalls = new AtomicInteger();
        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.deny(),
                (req, scopes) -> {
                    collectCalls.incrementAndGet();
                    return new DiagnosisFactCollectionResult("S1", NOW, NOW.plusSeconds(60), List.of(), false);
                },
                (scenario, facts, now) -> new DiagnosisRuleEvaluator.RuleEvaluationOutcome(List.of(), List.of()),
                new DefaultDiagnosisKnowledgeMatcher(List.of()),
                new DiagnosisProjectionBuilder(),
                req -> DiagnosisOutboundGate.OutboundGateDecision.allow(DiagnosisOutboundGate.OutboundPermit.NOOP),
                projection -> {
                    rankCalls.incrementAndGet();
                    return Optional.empty();
                },
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);

        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(sampleRequest(), true);

        assertThat(outcome.snapshot()).isNull();
        assertThat(outcome.degraded()).isTrue();
        assertThat(outcome.degradationReason()).isEqualTo(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(collectCalls.get()).isZero();
        assertThat(rankCalls.get()).isZero();
    }

    @Test
    @DisplayName("仅有单个可选检查项时直接输出确定性模板, 零模型调用")
    void shouldSkipModel_whenOnlyOneOptionalCheckExists() {
        AtomicInteger rankCalls = new AtomicInteger();
        AllowedCheck singleCheck = new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("E1"), false);
        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.allow(Set.of("BASIC")),
                (req, scopes) -> new DiagnosisFactCollectionResult(
                        "S1",
                        NOW,
                        NOW.plusSeconds(60),
                        List.of(new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60))),
                        false),
                (scenario, facts, now) ->
                        new DiagnosisRuleEvaluator.RuleEvaluationOutcome(List.of(), List.of(singleCheck)),
                new DefaultDiagnosisKnowledgeMatcher(List.of()),
                new DiagnosisProjectionBuilder(),
                req -> DiagnosisOutboundGate.OutboundGateDecision.allow(DiagnosisOutboundGate.OutboundPermit.NOOP),
                projection -> {
                    rankCalls.incrementAndGet();
                    return Optional.empty();
                },
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);

        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(sampleRequest(), true);

        assertThat(outcome.degraded()).isFalse();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.orderedChecks()).containsExactly(singleCheck);
        assertThat(rankCalls.get()).isZero();
    }

    @Test
    @DisplayName("多候选排序模型返回非法引用时安全回退模板并释放门控许可")
    void shouldFallbackToTemplateAndClosePermit_whenModelReturnsForgedReference() {
        AtomicInteger permitClosed = new AtomicInteger();
        AllowedCheck check1 = new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("F1"), false);
        AllowedCheck check2 = new AllowedCheck("C2", "CHECK_OUTBOX_BACKLOG", List.of("E1"), false);
        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.allow(Set.of("BASIC")),
                (req, scopes) -> new DiagnosisFactCollectionResult(
                        "S1",
                        NOW,
                        NOW.plusSeconds(60),
                        List.of(new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60))),
                        false),
                (scenario, facts, now) -> new DiagnosisRuleEvaluator.RuleEvaluationOutcome(
                        List.of(new EvidenceFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true)),
                        List.of(check1, check2)),
                new DefaultDiagnosisKnowledgeMatcher(List.of()),
                new DiagnosisProjectionBuilder(),
                req -> DiagnosisOutboundGate.OutboundGateDecision.allow(permitClosed::incrementAndGet),
                projection -> Optional.of(
                        new ModelRankingResult("S1", List.of(new RankedCheckItem("C_FORGED", List.of("E1"))))),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);

        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(sampleRequest(), true);

        assertThat(outcome.modelInvoked()).isTrue();
        assertThat(outcome.degraded()).isTrue();
        assertThat(outcome.degradationReason()).isEqualTo(DiagnosisRankingValidator.REJECT_UNKNOWN_CHECK);
        assertThat(outcome.orderedChecks()).containsExactly(check1, check2);
        assertThat(permitClosed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("排序适配器返回空结果时记录许可失败并安全降级回模板")
    void shouldRecordPermitFailureAndFallback_whenRankingPortReturnsEmpty() {
        AtomicInteger failuresRecorded = new AtomicInteger();
        AtomicInteger permitClosed = new AtomicInteger();
        AllowedCheck check1 = new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("E1"), false);
        AllowedCheck check2 = new AllowedCheck("C2", "CHECK_OUTBOX_BACKLOG", List.of("E1"), false);
        DiagnosisOutboundGate.OutboundPermit permit = new DiagnosisOutboundGate.OutboundPermit() {
            @Override
            public void recordFailure() {
                failuresRecorded.incrementAndGet();
            }

            @Override
            public void close() {
                permitClosed.incrementAndGet();
            }
        };
        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.allow(Set.of("BASIC")),
                (req, scopes) -> new DiagnosisFactCollectionResult(
                        "S1",
                        NOW,
                        NOW.plusSeconds(60),
                        List.of(new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60))),
                        false),
                (scenario, facts, now) ->
                        new DiagnosisRuleEvaluator.RuleEvaluationOutcome(List.of(), List.of(check1, check2)),
                new DefaultDiagnosisKnowledgeMatcher(List.of()),
                new DiagnosisProjectionBuilder(),
                req -> DiagnosisOutboundGate.OutboundGateDecision.allow(permit),
                projection -> Optional.empty(),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);

        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(sampleRequest(), true);

        assertThat(outcome.modelInvoked()).isTrue();
        assertThat(outcome.degraded()).isTrue();
        assertThat(outcome.degradationReason())
                .isEqualTo(DefaultConsoleAiDiagnosisOrchestrator.REASON_MODEL_EMPTY_OR_UNAVAILABLE);
        assertThat(outcome.orderedChecks()).containsExactly(check1, check2);
        assertThat(failuresRecorded.get()).isEqualTo(1);
        assertThat(permitClosed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("禁用适配器或未实际触发外部模型调用时，modelInvoked=false 且仅释放预留预算不触发扣费结算")
    void shouldReleaseBudgetWithoutChargingWhenModelWasNotActuallyInvoked() {
        AllowedCheck check1 = new AllowedCheck("C1", "CHECK_A", List.of("E1"), false);
        AllowedCheck check2 = new AllowedCheck("C2", "CHECK_B", List.of("E1"), false);
        AtomicInteger invokedMarked = new AtomicInteger(0);
        AtomicInteger failuresRecorded = new AtomicInteger(0);
        AtomicInteger permitClosed = new AtomicInteger(0);
        DiagnosisOutboundGate.OutboundPermit permit = new DiagnosisOutboundGate.OutboundPermit() {
            @Override
            public void markModelInvoked() {
                invokedMarked.incrementAndGet();
            }

            @Override
            public void recordFailure() {
                failuresRecorded.incrementAndGet();
            }

            @Override
            public void close() {
                permitClosed.incrementAndGet();
            }
        };

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = new DefaultConsoleAiDiagnosisOrchestrator(
                req -> DiagnosisAuthorizationDecision.allow(Set.of("BASIC")),
                (req, scopes) -> new DiagnosisFactCollectionResult(
                        "S1",
                        NOW,
                        NOW.plusSeconds(60),
                        List.of(new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker",
                                NOW,
                                NOW,
                                NOW.plusSeconds(60))),
                        false),
                (scenario, facts, now) ->
                        new DiagnosisRuleEvaluator.RuleEvaluationOutcome(List.of(), List.of(check1, check2)),
                new DefaultDiagnosisKnowledgeMatcher(List.of()),
                new DiagnosisProjectionBuilder(),
                req -> DiagnosisOutboundGate.OutboundGateDecision.allow(permit),
                new DisabledDiagnosisRankingAdapter(),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);

        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(sampleRequest(), true);

        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.degraded()).isTrue();
        assertThat(invokedMarked.get()).isZero();
        assertThat(failuresRecorded.get()).isZero();
        assertThat(permitClosed.get()).isEqualTo(1);
    }

    private static DiagnosisRequest sampleRequest() {
        return new DiagnosisRequest(
                "tenant-a",
                "user-1",
                Set.of("ROLE_ADMIN"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                NOW);
    }
}
