package io.github.pinpols.batch.console.domain.observability.view.dashboard;

import java.math.BigDecimal;

/** Dashboard 周期同比增减统计视图（今日 vs 昨日，或近 N 天 vs 前 N 天）。 */
public record PeriodComparisonView(
        int periodDays,
        MetricDeltaView jobTotal,
        MetricDeltaView jobFailed,
        MetricDeltaView alertTotal,
        MetricDeltaView slaBreached,
        RateDeltaView slaAttainmentRate) {

    public record MetricDeltaView(long current, long previous, long delta, BigDecimal deltaPercent) {}

    public record RateDeltaView(BigDecimal currentRate, BigDecimal previousRate, BigDecimal deltaPoints) {}
}
