package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

/** 诊断目标对象类型白名单。 */
public enum DiagnosisTargetType {
    JOB_INSTANCE,
    WORKFLOW_RUN,
    DEAD_LETTER,
    FILE_RECORD,
    CONFIG_RELEASE,
    DAILY_REPORT
}
