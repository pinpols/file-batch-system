package io.github.pinpols.batch.console.domain.observability.view.dashboard;

/** 告警周期对比 SQL 投影行（当前窗口 vs 上一等长窗口）。 */
public record AlertPeriodComparisonRowView(Long currentTotal, Long previousTotal) {}
