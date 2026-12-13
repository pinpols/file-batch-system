package io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis;

import java.util.Optional;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;

/**
 * 默认关闭的诊断排序推理适配器（Fail-Closed 占位实现）。
 *
 * <p>在 H03 模型接入获批并完成结构化输出契约测试前，所有诊断排序请求默认返回 {@link Optional#empty()}，由编排层稳定回退至服务端确定性模板，确保零外发调用。
 */
public final class DisabledDiagnosisRankingAdapter implements DiagnosisRankingPort {

    @Override
    public Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection) {
        return Optional.empty();
    }

    @Override
    public RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
        return RankingInvocationOutcome.notInvoked();
    }
}
