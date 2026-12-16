package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

/** 诊断有效性反馈有限原因码枚举（H10，不采集业务原文）。 */
public enum DiagnosisFeedbackReasonCode {
    ACCURATE_ROOT_CAUSE,
    USEFUL_CHECK_ORDER,
    MISSED_EVIDENCE,
    INCORRECT_RANKING,
    STALE_SNAPSHOT,
    OTHER
}
