package io.github.pinpols.batch.console.domain.observability.view.dashboard;

/** 作业及 SLA 周期对比 SQL 投影行（当前窗口 vs 上一等长窗口）。 */
public record JobPeriodComparisonRowView(
        Long currentTotal,
        Long previousTotal,
        Long currentFailed,
        Long previousFailed,
        Long currentSlaBreached,
        Long previousSlaBreached,
        Long currentSlaOnTime,
        Long previousSlaOnTime,
        Long currentSlaTotal,
        Long previousSlaTotal) {}
