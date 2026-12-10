package io.github.pinpols.batch.console.domain.observability.view.dashboard;

import java.time.Instant;
import java.util.List;

/** Dashboard 亚日级（15 分钟 / 1 小时）分桶趋势聚合视图。 */
public record RealtimeTrendView(
        int windowHours,
        int bucketMinutes,
        List<JobBucketView> jobs,
        List<AlertBucketView> alerts,
        List<SlaBucketCountView> sla) {

    public record JobBucketView(Instant bucketStart, long succeeded, long running, long failed, long other) {}

    public record AlertBucketView(Instant bucketStart, long critical, long warning, long info) {}

    public record SlaBucketCountView(Instant bucketStart, long onTime, long breached) {}
}
