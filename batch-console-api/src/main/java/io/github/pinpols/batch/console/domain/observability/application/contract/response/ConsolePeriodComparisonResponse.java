package io.github.pinpols.batch.console.domain.observability.application.contract.response;

import java.math.BigDecimal;

import io.github.pinpols.batch.console.domain.observability.view.dashboard.PeriodComparisonView;

/** dashboard period-comparison 响应：今日 vs 昨日或近 N 天 vs 前 N 天的增减统计。 */
public record ConsolePeriodComparisonResponse(
        int periodDays,
        MetricDeltaEntry jobTotal,
        MetricDeltaEntry jobFailed,
        MetricDeltaEntry alertTotal,
        MetricDeltaEntry slaBreached,
        RateDeltaEntry slaAttainmentRate) {

    public record MetricDeltaEntry(long current, long previous, long delta, BigDecimal deltaPercent) {

        static MetricDeltaEntry from(PeriodComparisonView.MetricDeltaView view) {
            if (view == null) {
                return new MetricDeltaEntry(0L, 0L, 0L, null);
            }
            return new MetricDeltaEntry(view.current(), view.previous(), view.delta(), view.deltaPercent());
        }
    }

    public record RateDeltaEntry(BigDecimal currentRate, BigDecimal previousRate, BigDecimal deltaPoints) {

        static RateDeltaEntry from(PeriodComparisonView.RateDeltaView view) {
            if (view == null) {
                return new RateDeltaEntry(null, null, null);
            }
            return new RateDeltaEntry(view.currentRate(), view.previousRate(), view.deltaPoints());
        }
    }

    public static ConsolePeriodComparisonResponse from(PeriodComparisonView view) {
        if (view == null) {
            return null;
        }
        return new ConsolePeriodComparisonResponse(
                view.periodDays(),
                MetricDeltaEntry.from(view.jobTotal()),
                MetricDeltaEntry.from(view.jobFailed()),
                MetricDeltaEntry.from(view.alertTotal()),
                MetricDeltaEntry.from(view.slaBreached()),
                RateDeltaEntry.from(view.slaAttainmentRate()));
    }
}
