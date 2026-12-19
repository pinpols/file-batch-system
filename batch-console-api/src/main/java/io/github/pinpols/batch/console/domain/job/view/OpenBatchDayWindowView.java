package io.github.pinpols.batch.console.domain.job.view;

import java.time.Instant;
import java.time.LocalDate;

/** 租户当前开放业务日的日期与截断截止时刻投影。 */
public record OpenBatchDayWindowView(LocalDate bizDate, Instant cutoffAt) {}
