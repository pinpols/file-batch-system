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

    /**
     * 带外发调用事实的排序入口，区分「未实际发起模型调用（应释放预留预算）」与「已实际发起调用（应实测或保守结算）」。
     */
    default RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
        return RankingInvocationOutcome.invoked(rank(projection));
    }

    /** 单次排序推理调用事实：明确是否真正触达外部模型，防止零调用误扣租户预算。 */
    record RankingInvocationOutcome(boolean modelInvoked, Optional<ModelRankingResult> result) {

        public RankingInvocationOutcome {
            result = result == null ? Optional.empty() : result;
        }

        public static RankingInvocationOutcome notInvoked() {
            return new RankingInvocationOutcome(false, Optional.empty());
        }

        public static RankingInvocationOutcome invoked(Optional<ModelRankingResult> result) {
            return new RankingInvocationOutcome(true, result);
        }
    }
}
