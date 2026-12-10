package io.github.pinpols.batch.console.domain.observability.view.dashboard;

import java.time.Instant;

/** 实时趋势单个时间桶按状态计数的 SQL 投影行。 */
public record BucketStatusCountView(Instant bucketStart, String status, Long count) {}
