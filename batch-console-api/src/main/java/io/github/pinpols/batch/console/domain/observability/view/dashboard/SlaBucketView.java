package io.github.pinpols.batch.console.domain.observability.view.dashboard;

import java.time.Instant;

/** 实时趋势单个时间桶 SLA 达标与违约计数的 SQL 投影行。 */
public record SlaBucketView(Instant bucketStart, Long breached, Long onTime) {}
