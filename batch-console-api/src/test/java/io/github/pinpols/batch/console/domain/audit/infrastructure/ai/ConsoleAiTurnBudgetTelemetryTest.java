package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Console AI 轮次预算估算")
class ConsoleAiTurnBudgetTelemetryTest {

    private final ConsoleAiTurnBudgetTelemetry telemetry = new ConsoleAiTurnBudgetTelemetry();

    @Test
    @DisplayName("分项估算字符与 Token，并按实际 usage 形成校准")
    void shouldEstimatePromptPartsAndCalibrateMeasuredUsage() {
        ConsoleAiTurnBudgetTelemetry.Estimate estimate = telemetry.estimate("系统", "hello", List.of("历史"));

        assertThat(estimate.systemChars()).isEqualTo(2);
        assertThat(estimate.userChars()).isEqualTo(5);
        assertThat(estimate.historyChars()).isEqualTo(2);
        assertThat(estimate.estimatedPromptTokens()).isEqualTo(6);

        ConsoleAiTurnBudgetTelemetry.Calibration calibration = telemetry.compare(estimate, 9, 3);
        assertThat(calibration.measured()).isTrue();
        assertThat(calibration.promptTokenDeviation()).isEqualTo(3);
        assertThat(calibration.promptTokenRatio()).isEqualTo(1.5);
    }

    @Test
    @DisplayName("缺少 provider usage 时保持未测量")
    void shouldLeaveMissingProviderUsageUnmeasured() {
        ConsoleAiTurnBudgetTelemetry.Estimate estimate = telemetry.estimate("system", "user", List.of());

        ConsoleAiTurnBudgetTelemetry.Calibration calibration = telemetry.compare(estimate, null, null);

        assertThat(calibration.measured()).isFalse();
        assertThat(calibration.actualPromptTokens()).isNull();
    }

    @Test
    @DisplayName("非正数 usage 视为未测量，不记录为零成本")
    void shouldTreatNonPositiveUsageAsUnmeasured() {
        ConsoleAiTurnBudgetTelemetry.Estimate estimate = telemetry.estimate("system", "user", List.of());

        assertThat(telemetry.compare(estimate, -1, -2).measured()).isFalse();
        assertThat(telemetry.compare(estimate, 0, 0).measured()).isFalse();
    }

    @Test
    @DisplayName("估算 Token 为零时不产生有效倍率")
    void shouldOmitRatio_whenEstimatorCannotProduceTokens() {
        ConsoleAiTurnBudgetTelemetry.Estimate empty = telemetry.estimate("", "", List.of(""));

        ConsoleAiTurnBudgetTelemetry.Calibration calibration = telemetry.compare(empty, 5, 0);

        assertThat(calibration.measured()).isTrue();
        assertThat(calibration.promptTokenRatio()).isNaN();
    }

    @Test
    @DisplayName("CJK、日文、韩文与拉丁字符按保守口径估算")
    void shouldCountCjkJapaneseKoreanAndLatinScriptsConservatively() {
        int cjkTokens = telemetry.estimate(null, "系统", null).userTokens();
        int japaneseTokens = telemetry.estimate(null, "システム", null).userTokens();
        int latinTokens = telemetry.estimate(null, "abc", null).userTokens();
        int punctuationTokens = telemetry.estimate(null, "!!", null).userTokens();

        assertThat(cjkTokens).isEqualTo(2);
        assertThat(japaneseTokens).isEqualTo(4);
        assertThat(latinTokens).isEqualTo(1);
        assertThat(punctuationTokens).isEqualTo(1);
    }
}
