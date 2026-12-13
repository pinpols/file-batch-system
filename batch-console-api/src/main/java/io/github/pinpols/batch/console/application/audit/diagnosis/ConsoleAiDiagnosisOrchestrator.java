package io.github.pinpols.batch.console.application.audit.diagnosis;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;

/**
 * Console AI 诊断编排应用服务入口。
 *
 * <p>将“只读事实卡（零模型调用）”与“可选候选排序（门控 + 最多一次模型调用 + 先校验后展示）”明确分离。
 */
public interface ConsoleAiDiagnosisOrchestrator {

    /** 仅计算授权事实卡、确定性规则发现与本地知识匹配；保证零模型调用，且实现不得经由排序方法。 */
    DiagnosisOutcome diagnoseFacts(DiagnosisRequest request);

    /** 在事实卡基础上按需执行候选检查项排序；未开启、单候选、拒绝或校验失败时安全回退模板。 */
    DiagnosisOutcome diagnoseWithOptionalRanking(DiagnosisRequest request, boolean rankingRequested);
}
