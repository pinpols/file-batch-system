package io.github.pinpols.batch.console.domain.audit.view;

/** 单租户按审计决策类型聚合的月度计数行（不含提示正文或技能明细）。 */
public record ConsoleAiAuditDecisionCountView(String promptDecision, long count) {}
