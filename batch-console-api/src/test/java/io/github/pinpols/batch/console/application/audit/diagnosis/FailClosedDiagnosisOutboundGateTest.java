package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;

@DisplayName("外发门控 fail-closed 测试: 首期默认拒绝一切外部模型排序许可")
class FailClosedDiagnosisOutboundGateTest {

    @Test
    @DisplayName("请求排序许可时固定返回拒绝和 MODEL_RANKING_DISABLED 原因码")
    void shouldAlwaysDenyOutboundRankingByDefault() {
        FailClosedDiagnosisOutboundGate gate = new FailClosedDiagnosisOutboundGate();
        DiagnosisRequest request = new DiagnosisRequest(
                "tenant-a",
                "admin-1",
                Set.of("ROLE_ADMIN"),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                1001L,
                Instant.parse("2026-12-12T10:00:00Z"));

        DiagnosisOutboundGate.OutboundGateDecision decision = gate.acquire(request);

        assertThat(decision.permitted()).isFalse();
        assertThat(decision.reasonCode()).isEqualTo(FailClosedDiagnosisOutboundGate.REASON_MODEL_RANKING_DISABLED);
        assertThat(decision.permit()).isSameAs(DiagnosisOutboundGate.OutboundPermit.NOOP);
    }
}
