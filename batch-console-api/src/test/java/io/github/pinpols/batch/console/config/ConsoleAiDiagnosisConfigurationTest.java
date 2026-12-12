package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;

@DisplayName("Console AI 诊断默认装配测试: 纯 Java 组件就绪且默认排序适配器 fail-closed")
class ConsoleAiDiagnosisConfigurationTest {

    @Test
    @DisplayName("默认装配提供无状态投影与校验组件, 且排序端口默认关闭返回空结果")
    void shouldProvideFailClosedRankingAdapterByDefault() {
        ConsoleAiDiagnosisConfiguration configuration = new ConsoleAiDiagnosisConfiguration();

        assertThat(configuration.diagnosisProjectionBuilder()).isNotNull();
        assertThat(configuration.diagnosisRankingValidator()).isNotNull();

        DiagnosisRankingPort port = configuration.diagnosisRankingPort();
        assertThat(port).isInstanceOf(DisabledDiagnosisRankingAdapter.class);
        assertThat(port.rank(new RedactedDiagnosisProjection(
                        "1", DiagnosisScenario.JOB_STUCK, "S1", List.of(), List.of(), List.of(), List.of())))
                .isEmpty();
    }
}
