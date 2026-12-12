package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.util.Objects;

/**
 * 首期 fail-closed 外发门控实现。
 *
 * <p>默认拒绝一切外部模型排序许可并返回明确原因码，确保首期事实卡与规则诊断链路零外部模型调用，同时保留 {@link DiagnosisOutboundGate} 端口供后续受控试点扩展。
 */
public final class FailClosedDiagnosisOutboundGate implements DiagnosisOutboundGate {

    public static final String REASON_MODEL_RANKING_DISABLED = "MODEL_RANKING_DISABLED";

    @Override
    public OutboundGateDecision acquire(DiagnosisRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        return OutboundGateDecision.deny(REASON_MODEL_RANKING_DISABLED);
    }
}
