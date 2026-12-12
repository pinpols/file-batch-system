package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

/**
 * Console AI 诊断场景枚举。
 *
 * <p>首批仅支持单实例失败与卡住排查；{@link #WORKFLOW_RUN} 仅作后续候选占位，未获独立评审前不得默认开放。
 */
public enum DiagnosisScenario {
    /** 单作业实例失败归因。 */
    JOB_FAILED,
    /** 单作业实例未继续推进/阻塞排查。 */
    JOB_STUCK,
    /** 工作流运行诊断（后续候选，须独立评审后启用）。 */
    WORKFLOW_RUN
}
