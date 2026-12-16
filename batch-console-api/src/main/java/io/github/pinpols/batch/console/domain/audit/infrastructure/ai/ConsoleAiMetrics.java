package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Console AI 成本 / 调用可观测指标。
 *
 * <p>成本的<b>可聚合总量</b>走这里的低基数 Micrometer 指标；成本的<b>租户维度</b>不进 metric tag(高基数会压垮监控,见 #782/#788),而是落
 * {@code console_ai_audit_log} 的 prompt_tokens/completion_tokens 列, 每租户成本靠审计表事后 SQL 聚合。
 *
 * <ul>
 *   <li>{@code batch.console.ai.tokens.total{type=prompt|completion}} — 累计 token 消耗(成本可观测)。
 *   <li>{@code batch.console.ai.requests.total{decision=approved|rejected|rate_limited|failed}} —
 *       调用结果分布(低基数 4 值)。
 *   <li>{@code batch.console.ai.budget.prompt.ratio} — 实际 prompt tokens 与字符预算估算的比值；
 *       大于 1 表示估算偏低。
 *   <li>{@code batch.console.ai.budget.prompt.deviation.abs} — 实际与估算的绝对偏差（tokens）。
 *       Micrometer 的 Summary 会忽略负数，所以这里记录绝对值；方向由 ratio 表达。
 * </ul>
 */
@Component
public class ConsoleAiMetrics {

    static final String TOKENS_METRIC = "batch.console.ai.tokens.total";
    static final String REQUESTS_METRIC = "batch.console.ai.requests.total";
    static final String BUDGET_PROMPT_DEVIATION_METRIC = "batch.console.ai.budget.prompt.deviation.abs";
    static final String BUDGET_PROMPT_RATIO_METRIC = "batch.console.ai.budget.prompt.ratio";
    static final String BUDGET_PROMPT_DEVIATION_BY_MODE_METRIC = "batch.console.ai.budget.prompt.deviation.abs.by_mode";
    static final String BUDGET_PROMPT_RATIO_BY_MODE_METRIC = "batch.console.ai.budget.prompt.ratio.by_mode";

    /** 门禁放行 + 模型成功应答。 */
    public static final String DECISION_APPROVED = "approved";

    /** 被提示词门禁(safety / scope / disabled)拒绝。 */
    public static final String DECISION_REJECTED = "rejected";

    /** 命中调用限流被拒(429)。 */
    public static final String DECISION_RATE_LIMITED = "rate_limited";

    /** 模型调用失败 / 超时 → 优雅降级。 */
    public static final String DECISION_FAILED = "failed";

    private final MeterRegistry meterRegistry;

    public ConsoleAiMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** 记录一次调用消耗的 token(仅成功调用有值；null / 非正数忽略)。 */
    public void recordTokens(Integer promptTokens, Integer completionTokens) {
        if (promptTokens != null && promptTokens > 0) {
            tokenCounter("prompt").increment(promptTokens);
        }
        if (completionTokens != null && completionTokens > 0) {
            tokenCounter("completion").increment(completionTokens);
        }
    }

    /** 记录一次调用的结果分布(低基数 decision tag,绝不带 tenant)。 */
    public void recordDecision(String decision) {
        meterRegistry.counter(REQUESTS_METRIC, "decision", decision).increment();
    }

    /** 仅在 provider 返回了可用 prompt usage 时记录校准；无租户、对象或文本标签。 */
    public void recordBudgetCalibration(ConsoleAiTurnBudgetTelemetry.Calibration calibration) {
        if (calibration == null || !calibration.measured()) {
            return;
        }
        String modeTag = calibration.mode().tagValue();
        double deviation = Math.abs(calibration.promptTokenDeviation());
        if (Double.isFinite(deviation)) {
            meterRegistry.summary(BUDGET_PROMPT_DEVIATION_METRIC).record(deviation);
            meterRegistry
                    .summary(BUDGET_PROMPT_DEVIATION_BY_MODE_METRIC, "mode", modeTag)
                    .record(deviation);
        }
        double ratio = calibration.promptTokenRatio();
        if (Double.isFinite(ratio)) {
            meterRegistry.summary(BUDGET_PROMPT_RATIO_METRIC).record(ratio);
            meterRegistry
                    .summary(BUDGET_PROMPT_RATIO_BY_MODE_METRIC, "mode", modeTag)
                    .record(ratio);
        }
    }

    private Counter tokenCounter(String type) {
        return meterRegistry.counter(TOKENS_METRIC, "type", type);
    }
}
