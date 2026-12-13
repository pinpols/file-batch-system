package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Console AI 诊断 Harness 低基数可观测指标组件（AI-SEC-11 / H04）。
 *
 * <p>严格遵守 Prometheus 低基数与非泄露约束：所有标签值均来自有限枚举白名单，严禁将 {@code tenantId}、{@code instanceId}、
 * 异常消息或任意动态字符串写入指标标签。当 {@link MeterRegistry} 不可用时安全跳过，不阻断诊断主链。
 *
 * <ul>
 *   <li>{@code batch.console.ai.diagnosis.requests{scenario,outcome}}
 *   <li>{@code batch.console.ai.diagnosis.ranking.degradations{reason}}
 *   <li>{@code batch.console.ai.diagnosis.duration{scenario,ranking_requested}}
 * </ul>
 */
public final class ConsoleAiDiagnosisMetrics {

    public static final String REQUESTS_METRIC = "batch.console.ai.diagnosis.requests";
    public static final String DEGRADATIONS_METRIC = "batch.console.ai.diagnosis.ranking.degradations";
    public static final String DURATION_METRIC = "batch.console.ai.diagnosis.duration";
    public static final String BUDGET_SETTLEMENT_FAILURES_METRIC =
            "batch.console.ai.diagnosis.budget.settlement.failures";

    public static final String TAG_SCENARIO = "scenario";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_REASON = "reason";
    public static final String TAG_RANKING_REQUESTED = "ranking_requested";

    private static final String SCENARIO_UNKNOWN = "UNKNOWN";

    private static final Set<String> VALIDATION_REJECTION_CODES = Set.of(
            DegradationReason.RANKING_VALIDATION_FAILED.name(),
            DiagnosisRankingValidator.REJECT_EMPTY_RESULT,
            DiagnosisRankingValidator.REJECT_SNAPSHOT_MISMATCH,
            DiagnosisRankingValidator.REJECT_DUPLICATE_CHECK,
            DiagnosisRankingValidator.REJECT_UNKNOWN_CHECK,
            DiagnosisRankingValidator.REJECT_UNKNOWN_SUPPORT_REF,
            DiagnosisRankingValidator.REJECT_MISSING_PREREQUISITE);

    public static final ConsoleAiDiagnosisMetrics NOOP = new ConsoleAiDiagnosisMetrics((MeterRegistry) null);

    private final MeterRegistry directMeterRegistry;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public ConsoleAiDiagnosisMetrics(MeterRegistry meterRegistry) {
        this.directMeterRegistry = meterRegistry;
        this.meterRegistryProvider = null;
    }

    public ConsoleAiDiagnosisMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.directMeterRegistry = null;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    /** 根据单次诊断编排结果统一记录请求分布、降级原因（若降级）与端到端耗时。 */
    public void recordOutcome(
            DiagnosisScenario scenario, boolean rankingRequested, DiagnosisOutcome outcome, Duration duration) {
        Objects.requireNonNull(outcome, "outcome must not be null");
        Outcome metricOutcome = classifyOutcome(outcome);
        recordRequest(scenario, metricOutcome);
        if (metricOutcome == Outcome.DEGRADED) {
            recordDegradation(outcome.degradationReason());
        }
        recordDuration(scenario, rankingRequested, duration);
    }

    /** 记录单次诊断请求结果分布（低基数 scenario / outcome 标签）。 */
    public void recordRequest(DiagnosisScenario scenario, Outcome outcome) {
        Objects.requireNonNull(outcome, "outcome must not be null");
        MeterRegistry registry = resolveRegistry();
        if (registry == null) {
            return;
        }
        String scenarioTag = resolveScenarioTag(scenario);
        Counter counter = registry.counter(REQUESTS_METRIC, TAG_SCENARIO, scenarioTag, TAG_OUTCOME, outcome.name());
        counter.increment();
    }

    /** 记录单次诊断排序预算结算失败（待补偿），不阻断确定性事实卡返回。 */
    public void recordBudgetSettlementFailure() {
        MeterRegistry registry = resolveRegistry();
        if (registry == null) {
            return;
        }
        registry.counter(BUDGET_SETTLEMENT_FAILURES_METRIC).increment();
    }

    /** 记录单次诊断排序降级原因，任何未知或动态原因码统一归一为 {@link DegradationReason#OTHER}。 */
    public void recordDegradation(String rawReason) {
        MeterRegistry registry = resolveRegistry();
        if (registry == null) {
            return;
        }
        DegradationReason normalized = normalizeDegradationReason(rawReason);
        Counter counter = registry.counter(DEGRADATIONS_METRIC, TAG_REASON, normalized.name());
        counter.increment();
    }

    /** 记录单次诊断请求耗时（低基数 scenario / ranking_requested 标签）。 */
    public void recordDuration(DiagnosisScenario scenario, boolean rankingRequested, Duration duration) {
        MeterRegistry registry = resolveRegistry();
        if (registry == null || duration == null) {
            return;
        }
        Duration safeDuration = duration.isNegative() ? Duration.ZERO : duration;
        String scenarioTag = resolveScenarioTag(scenario);
        String rankingTag = rankingRequested ? "true" : "false";
        Timer timer = registry.timer(DURATION_METRIC, TAG_SCENARIO, scenarioTag, TAG_RANKING_REQUESTED, rankingTag);
        timer.record(safeDuration);
    }

    /** 将内部降级码归一为受控低基数白名单枚举，避免任何动态文本或未登记码进入指标标签。 */
    public static DegradationReason normalizeDegradationReason(String rawReason) {
        if (EmptyValues.isBlank(rawReason)) {
            return DegradationReason.OTHER;
        }
        String trimmed = rawReason.trim();
        if (ControlledDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED.equals(trimmed)) {
            return DegradationReason.MODEL_RANKING_DISABLED;
        }
        if (ControlledDiagnosisOutboundGate.REASON_CONCURRENCY_LIMITED.equals(trimmed)) {
            return DegradationReason.RANKING_CONCURRENCY_LIMITED;
        }
        if (ControlledDiagnosisOutboundGate.REASON_CIRCUIT_OPEN.equals(trimmed)) {
            return DegradationReason.RANKING_CIRCUIT_OPEN;
        }
        if (DefaultConsoleAiDiagnosisOrchestrator.REASON_MODEL_EMPTY_OR_UNAVAILABLE.equals(trimmed)) {
            return DegradationReason.MODEL_RANKING_UNAVAILABLE;
        }
        if (VALIDATION_REJECTION_CODES.contains(trimmed)) {
            return DegradationReason.RANKING_VALIDATION_FAILED;
        }
        return DegradationReason.OTHER;
    }

    static Outcome classifyOutcome(DiagnosisOutcome outcome) {
        if (outcome.snapshot() == null) {
            return Outcome.UNAVAILABLE;
        }
        if (outcome.degraded()) {
            return Outcome.DEGRADED;
        }
        return outcome.modelInvoked() ? Outcome.MODEL_RANKED : Outcome.TEMPLATE_ONLY;
    }

    private MeterRegistry resolveRegistry() {
        if (directMeterRegistry != null) {
            return directMeterRegistry;
        }
        return meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable();
    }

    private static String resolveScenarioTag(DiagnosisScenario scenario) {
        return scenario == null ? SCENARIO_UNKNOWN : scenario.name();
    }

    /** 请求结果低基数枚举。 */
    public enum Outcome {
        TEMPLATE_ONLY,
        MODEL_RANKED,
        DEGRADED,
        UNAVAILABLE
    }

    /** 排序降级原因低基数白名单枚举。 */
    public enum DegradationReason {
        MODEL_RANKING_DISABLED,
        RANKING_CONCURRENCY_LIMITED,
        RANKING_CIRCUIT_OPEN,
        MODEL_RANKING_UNAVAILABLE,
        RANKING_VALIDATION_FAILED,
        OTHER
    }
}
