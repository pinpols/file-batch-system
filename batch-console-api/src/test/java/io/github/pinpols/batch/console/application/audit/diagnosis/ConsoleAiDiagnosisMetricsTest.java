package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Console AI 诊断低基数可观测指标测试: 计数、计时、降级码白名单归一与非泄露约束")
class ConsoleAiDiagnosisMetricsTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final Set<String> ALLOWED_TAG_KEYS = Set.of(
            ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
            ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
            ConsoleAiDiagnosisMetrics.TAG_REASON,
            ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED);

    @Test
    @DisplayName("四种编排路径均准确记录 requests 计数与 duration 计时, 仅降级路径递增 degradations")
    void shouldRecordRequestsDurationAndDegradationsAcrossAllOutcomes() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(registry);
        EvidenceSnapshot snapshot = sampleSnapshot(DiagnosisScenario.JOB_STUCK);

        DiagnosisOutcome templateOnly = new DiagnosisOutcome(snapshot, List.of(), List.of(), false, null, false);
        DiagnosisOutcome modelRanked = new DiagnosisOutcome(snapshot, List.of(), List.of(), false, null, true);
        DiagnosisOutcome degraded = new DiagnosisOutcome(
                snapshot, List.of(), List.of(), true, ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN, false);
        DiagnosisOutcome unavailable = DiagnosisOutcome.unavailable(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);

        metrics.recordOutcome(DiagnosisScenario.JOB_STUCK, false, templateOnly, Duration.ofMillis(12));
        metrics.recordOutcome(DiagnosisScenario.JOB_STUCK, true, modelRanked, Duration.ofMillis(45));
        metrics.recordOutcome(DiagnosisScenario.JOB_FAILED, true, degraded, Duration.ofMillis(18));
        metrics.recordOutcome(DiagnosisScenario.JOB_FAILED, false, unavailable, Duration.ofMillis(3));

        assertThat(registry.counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_STUCK.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.TEMPLATE_ONLY.name())
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_STUCK.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.MODEL_RANKED.name())
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.DEGRADED.name())
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.counter(
                                ConsoleAiDiagnosisMetrics.REQUESTS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_OUTCOME,
                                ConsoleAiDiagnosisMetrics.Outcome.UNAVAILABLE.name())
                        .count())
                .isEqualTo(1.0);

        assertThat(registry.counter(
                                ConsoleAiDiagnosisMetrics.DEGRADATIONS_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_REASON,
                                ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_CIRCUIT_OPEN.name())
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.find(ConsoleAiDiagnosisMetrics.DEGRADATIONS_METRIC).counters())
                .hasSize(1);

        assertThat(registry.timer(
                                ConsoleAiDiagnosisMetrics.DURATION_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_STUCK.name(),
                                ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED,
                                "false")
                        .count())
                .isEqualTo(1L);
        assertThat(registry.timer(
                                ConsoleAiDiagnosisMetrics.DURATION_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_STUCK.name(),
                                ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED,
                                "true")
                        .count())
                .isEqualTo(1L);
        assertThat(registry.timer(
                                ConsoleAiDiagnosisMetrics.DURATION_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED,
                                "true")
                        .count())
                .isEqualTo(1L);
        assertThat(registry.timer(
                                ConsoleAiDiagnosisMetrics.DURATION_METRIC,
                                ConsoleAiDiagnosisMetrics.TAG_SCENARIO,
                                DiagnosisScenario.JOB_FAILED.name(),
                                ConsoleAiDiagnosisMetrics.TAG_RANKING_REQUESTED,
                                "false")
                        .count())
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("已知降级码映射为白名单枚举, 校验拒绝码归一为 RANKING_VALIDATION_FAILED, 未知或动态文本归一为 OTHER")
    void shouldNormalizeKnownValidationAndUnknownDegradationReasons() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(registry);

        metrics.recordDegradation(ControlledDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED);
        metrics.recordDegradation(ControlledDiagnosisOutboundGate.REASON_CONCURRENCY_LIMITED);
        metrics.recordDegradation(ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);
        metrics.recordDegradation(DefaultConsoleAiDiagnosisOrchestrator.REASON_MODEL_EMPTY_OR_UNAVAILABLE);

        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_UNKNOWN_CHECK);
        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_SNAPSHOT_MISMATCH);
        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_UNKNOWN_SUPPORT_REF);
        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_MISSING_PREREQUISITE);
        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_DUPLICATE_CHECK);
        metrics.recordDegradation(DiagnosisRankingValidator.REJECT_EMPTY_RESULT);

        metrics.recordDegradation(null);
        metrics.recordDegradation("   ");
        metrics.recordBudgetSettlementFailure();
        assertThat(registry.counter(ConsoleAiDiagnosisMetrics.BUDGET_SETTLEMENT_FAILURES_METRIC)
                        .count())
                .isEqualTo(1.0);
        metrics.recordDegradation(DefaultConsoleAiDiagnosisOrchestrator.REASON_ATTEMPT_CONFLICT);
        metrics.recordDegradation("tenant-alpha:instance-9981:java.sql.SQLException:SYNTH_L4_TOKEN_SECRET");

        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_DISABLED))
                .isEqualTo(1.0);
        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_CONCURRENCY_LIMITED))
                .isEqualTo(1.0);
        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_CIRCUIT_OPEN))
                .isEqualTo(1.0);
        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.MODEL_RANKING_UNAVAILABLE))
                .isEqualTo(1.0);
        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.RANKING_VALIDATION_FAILED))
                .isEqualTo(6.0);
        assertThat(degradationCount(registry, ConsoleAiDiagnosisMetrics.DegradationReason.OTHER))
                .isEqualTo(4.0);
    }

    @Test
    @DisplayName("高基数标识与敏感异常文本永不出现在任何指标标签键或标签值中")
    void shouldNeverEmitHighCardinalityOrSensitiveValuesInMetricTags() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConsoleAiDiagnosisMetrics metrics = new ConsoleAiDiagnosisMetrics(registry);

        metrics.recordRequest(DiagnosisScenario.JOB_FAILED, ConsoleAiDiagnosisMetrics.Outcome.DEGRADED);
        metrics.recordDegradation("tenant-alpha:1001:SYNTH_L3_ACCOUNT_9981:SYNTH_L4_TOKEN_SECRET");
        metrics.recordDuration(DiagnosisScenario.JOB_FAILED, true, Duration.ofMillis(25));

        assertThat(registry.getMeters()).isNotEmpty();
        for (Meter meter : registry.getMeters()) {
            for (Tag tag : meter.getId().getTags()) {
                assertThat(ALLOWED_TAG_KEYS).contains(tag.getKey());
                assertThat(tag.getKey()).doesNotContain("tenant", "instance", "user", "error", "exception");
                assertThat(tag.getValue())
                        .doesNotContain("tenant-alpha")
                        .doesNotContain("1001")
                        .doesNotContain("SYNTH_L3_ACCOUNT_9981")
                        .doesNotContain("SYNTH_L4_TOKEN_SECRET");
            }
        }
    }

    @Test
    @DisplayName("MeterRegistry 缺失或 ObjectProvider 返回空时安全跳过不抛异常")
    @SuppressWarnings("unchecked")
    void shouldSafelyNoopWhenMeterRegistryIsUnavailable() {
        ObjectProvider<MeterRegistry> emptyProvider = mock(ObjectProvider.class);
        when(emptyProvider.getIfAvailable()).thenReturn(null);
        ConsoleAiDiagnosisMetrics fromEmptyProvider = new ConsoleAiDiagnosisMetrics(emptyProvider);
        ConsoleAiDiagnosisMetrics fromNullRegistry = new ConsoleAiDiagnosisMetrics((MeterRegistry) null);
        DiagnosisOutcome unavailable = DiagnosisOutcome.unavailable(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);

        assertThatCode(() -> {
                    fromEmptyProvider.recordOutcome(
                            DiagnosisScenario.JOB_STUCK, true, unavailable, Duration.ofMillis(5));
                    fromEmptyProvider.recordDegradation("ANY_REASON");
                    fromNullRegistry.recordOutcome(
                            DiagnosisScenario.JOB_FAILED, false, unavailable, Duration.ofMillis(5));
                    ConsoleAiDiagnosisMetrics.NOOP.recordDegradation(
                            ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN);
                })
                .doesNotThrowAnyException();
    }

    private static double degradationCount(
            SimpleMeterRegistry registry, ConsoleAiDiagnosisMetrics.DegradationReason reason) {
        return registry.counter(
                        ConsoleAiDiagnosisMetrics.DEGRADATIONS_METRIC,
                        ConsoleAiDiagnosisMetrics.TAG_REASON,
                        reason.name())
                .count();
    }

    private static EvidenceSnapshot sampleSnapshot(DiagnosisScenario scenario) {
        return new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                scenario,
                "S-1001-1",
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of());
    }
}
