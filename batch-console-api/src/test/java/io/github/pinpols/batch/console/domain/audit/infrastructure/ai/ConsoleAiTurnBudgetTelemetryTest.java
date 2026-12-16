package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;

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

    @Test
    @DisplayName("注册工具未触发调用时计入 Schema 开销并归类为 TOOLS_ATTACHED")
    void shouldIncludeToolSchemaTokens_whenToolsAttachedWithoutInvocation() {
        String schema = ConsoleAiTools.declaredToolSchemaDescriptor();
        assertThat(schema).contains("getClusterDiagnostics").contains("getJobInstance");

        ConsoleAiTurnBudgetTelemetry.Estimate plain = telemetry.estimate("系统提示", "查询状态", List.of());
        ConsoleAiTurnBudgetTelemetry.Estimate withTools = telemetry.estimate(
                "系统提示",
                "查询状态",
                List.of(),
                new ConsoleAiTurnBudgetTelemetry.ToolUsageContext(true, schema, 0, List.of()));

        assertThat(withTools.mode()).isEqualTo(ConsoleAiTurnBudgetTelemetry.BudgetMode.TOOLS_ATTACHED);
        assertThat(withTools.toolSchemaTokens()).isGreaterThan(300);
        assertThat(withTools.estimatedPromptTokens())
                .isEqualTo(plain.estimatedPromptTokens() + withTools.toolSchemaTokens());
    }

    @Test
    @DisplayName("触发 1 次工具调用回环时累计重放基础提示与工具输出，使 2026-12-16 实测载荷比值落在 0.7..1.3")
    void shouldCalibrateToolInvokedTurnIntoTargetRatioBand() {
        String schema = ConsoleAiTools.declaredToolSchemaDescriptor();
        // 复现 2026-12-16 DeepSeek 实测：单轮纯文本约 4498 tokens，附带工具并触发 1 次 getClusterDiagnostics 后实际 prompt=11231
        String simulatedPromptPayload = "中".repeat(4498);
        String simulatedToolResult = "clusterHealthy=false onlineWorkers=0 offlineWorkers=4 pendingEvents=0 ".repeat(8);

        ConsoleAiTurnBudgetTelemetry.Estimate estimate = telemetry.estimate(
                "",
                simulatedPromptPayload,
                List.of(),
                new ConsoleAiTurnBudgetTelemetry.ToolUsageContext(true, schema, 1, List.of(simulatedToolResult)));
        ConsoleAiTurnBudgetTelemetry.Calibration calibration = telemetry.compare(estimate, 11231, 925);

        assertThat(estimate.mode()).isEqualTo(ConsoleAiTurnBudgetTelemetry.BudgetMode.TOOLS_INVOKED);
        assertThat(calibration.mode()).isEqualTo(ConsoleAiTurnBudgetTelemetry.BudgetMode.TOOLS_INVOKED);
        assertThat(calibration.measured()).isTrue();
        assertThat(calibration.promptTokenRatio()).isBetween(0.7d, 1.3d);
    }
}
