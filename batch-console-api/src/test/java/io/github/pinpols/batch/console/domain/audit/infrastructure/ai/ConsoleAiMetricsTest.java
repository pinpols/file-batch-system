package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Console AI 预算校准指标")
class ConsoleAiMetricsTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final ConsoleAiMetrics metrics = new ConsoleAiMetrics(meterRegistry);

    @Test
    @DisplayName("实际 usage 存在时记录绝对偏差与估算倍率，且不携带标签")
    void shouldRecordAbsoluteDeviationAndRatioForMeasuredUsage() {
        metrics.recordBudgetCalibration(new ConsoleAiTurnBudgetTelemetry.Calibration(9, 3, -3.0d, 1.5d));

        DistributionSummary deviation = meterRegistry
                .find(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_METRIC)
                .summary();
        DistributionSummary ratio =
                meterRegistry.find(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC).summary();
        assertThat(deviation).isNotNull();
        assertThat(deviation.count()).isEqualTo(1);
        assertThat(deviation.totalAmount()).isEqualTo(3.0d);
        assertThat(deviation.getId().getTags()).isEmpty();
        assertThat(ratio).isNotNull();
        assertThat(ratio.count()).isEqualTo(1);
        assertThat(ratio.totalAmount()).isEqualTo(1.5d);
        assertThat(ratio.getId().getTags()).isEmpty();
    }

    @Test
    @DisplayName("缺少 provider usage 时不创建校准指标")
    void shouldNotRecordCalibrationWithoutProviderUsage() {
        metrics.recordBudgetCalibration(ConsoleAiTurnBudgetTelemetry.Calibration.unmeasured());

        assertThat(meterRegistry
                        .find(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_METRIC)
                        .summary())
                .isNull();
        assertThat(meterRegistry
                        .find(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC)
                        .summary())
                .isNull();
    }

    @Test
    @DisplayName("估算为零时不记录无效倍率，但仍记录绝对偏差")
    void shouldRecordDeviationWithoutUndefinedRatio() {
        metrics.recordBudgetCalibration(new ConsoleAiTurnBudgetTelemetry.Calibration(4, 2, 4.0d, Double.NaN));

        assertThat(meterRegistry
                        .find(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_METRIC)
                        .summary()
                        .count())
                .isEqualTo(1);
        assertThat(meterRegistry
                        .find(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC)
                        .summary())
                .isNull();
    }

    @Test
    @DisplayName("按模式分别记录低基数 mode 标签（plain/tools_attached/tools_invoked），且保持旧指标无标签")
    void shouldRecordModeTaggedBudgetCalibrationWithoutPollutingLegacyMetrics() {
        metrics.recordBudgetCalibration(new ConsoleAiTurnBudgetTelemetry.Calibration(
                11231, 925, 120.0d, 1.01d, ConsoleAiTurnBudgetTelemetry.BudgetMode.TOOLS_INVOKED));

        DistributionSummary legacyRatio =
                meterRegistry.find(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC).summary();
        DistributionSummary modeRatio = meterRegistry
                .find(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_BY_MODE_METRIC)
                .tag("mode", "tools_invoked")
                .summary();
        DistributionSummary modeDev = meterRegistry
                .find(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_BY_MODE_METRIC)
                .tag("mode", "tools_invoked")
                .summary();

        assertThat(legacyRatio).isNotNull();
        assertThat(legacyRatio.getId().getTags()).isEmpty();
        assertThat(modeRatio).isNotNull();
        assertThat(modeRatio.count()).isEqualTo(1);
        assertThat(modeRatio.totalAmount()).isEqualTo(1.01d);
        assertThat(modeDev).isNotNull();
        assertThat(modeDev.totalAmount()).isEqualTo(120.0d);
    }
}
