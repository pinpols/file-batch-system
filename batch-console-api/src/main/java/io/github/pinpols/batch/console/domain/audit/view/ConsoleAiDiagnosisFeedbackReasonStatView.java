package io.github.pinpols.batch.console.domain.audit.view;

/** 单租户按反馈原因码聚合的计数行。 */
public record ConsoleAiDiagnosisFeedbackReasonStatView(String reasonCode, long count) {}
