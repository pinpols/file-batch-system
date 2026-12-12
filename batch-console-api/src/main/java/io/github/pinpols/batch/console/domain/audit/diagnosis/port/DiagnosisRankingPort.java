package io.github.pinpols.batch.console.domain.audit.diagnosis.port;

import java.util.Optional;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;

/**
 * 诊断候选排序推理端口（由 {@code domain.audit.infrastructure.ai.diagnosis} 实现）。
 *
 * <p>契约红线：
 *
 * <ul>
 *   <li>仅接收最小脱敏投影 {@link RedactedDiagnosisProjection}，不含真实对象 ID、租户名、URL、权限与原始日志。
 *   <li>每次显式诊断请求最多触发一次外部推理，不启用模型工具调用、自动重试或跨供应商故障切换。
 *   <li>返回 {@link Optional#empty()} 或未通过校验时，由调用方安全回退至服务端确定性模板。
 * </ul>
 */
public interface DiagnosisRankingPort {

    Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection);
}
