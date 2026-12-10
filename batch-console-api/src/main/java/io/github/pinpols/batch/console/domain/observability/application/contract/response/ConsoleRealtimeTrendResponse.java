package io.github.pinpols.batch.console.domain.observability.application.contract.response;

import java.time.Instant;
import java.util.List;

import io.github.pinpols.batch.console.domain.observability.view.dashboard.RealtimeTrendView;

/** dashboard realtime-trends 响应：按 15 分钟 / 1 小时分桶的作业、告警与 SLA 实时趋势。 */
public record ConsoleRealtimeTrendResponse(
        int windowHours,
        int bucketMinutes,
        List<JobBucketEntry> jobs,
        List<AlertBucketEntry> alerts,
        List<SlaBucketEntry> sla) {

    public record JobBucketEntry(Instant bucketStart, long succeeded, long running, long failed, long other) {

        static JobBucketEntry from(RealtimeTrendView.JobBucketView row) {
            return new JobBucketEntry(row.bucketStart(), row.succeeded(), row.running(), row.failed(), row.other());
        }
    }

    public record AlertBucketEntry(Instant bucketStart, long critical, long warning, long info) {

        static AlertBucketEntry from(RealtimeTrendView.AlertBucketView row) {
            return new AlertBucketEntry(row.bucketStart(), row.critical(), row.warning(), row.info());
        }
    }

    public record SlaBucketEntry(Instant bucketStart, long onTime, long breached) {

        static SlaBucketEntry from(RealtimeTrendView.SlaBucketCountView row) {
            return new SlaBucketEntry(row.bucketStart(), row.onTime(), row.breached());
        }
    }

    public static ConsoleRealtimeTrendResponse from(RealtimeTrendView view) {
        if (view == null) {
            return null;
        }
        return new ConsoleRealtimeTrendResponse(
                view.windowHours(),
                view.bucketMinutes(),
                view.jobs().stream().map(JobBucketEntry::from).toList(),
                view.alerts().stream().map(AlertBucketEntry::from).toList(),
                view.sla().stream().map(SlaBucketEntry::from).toList());
    }
}
