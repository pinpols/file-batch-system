package io.github.pinpols.batch.console.domain.observability.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.pinpols.batch.common.enums.BatchLifecycleStatus;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.domain.observability.mapper.ConsoleDashboardQueryMapper;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.ActivePartitionView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.AlertPeriodComparisonRowView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.AlertTrendView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.BucketSeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.BucketStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DayCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DaySeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DayStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.ExecutionProgressView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.JobPeriodComparisonRowView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.JobStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.PeriodComparisonView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.RealtimeTrendView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaBucketView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaComplianceView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaDayView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaJobReportView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaReportView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.StatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TenantUsageView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TriggerStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TypeCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerCapacityView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerGroupStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerLoadView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

@Service
@Transactional(readOnly = true)
public class ConsoleDashboardQueryService {

    private static final String DASHBOARD_CACHE_PREFIX = "dashboard:";
    // null status 占位，保持历史 dashboard wire 兼容。
    private static final String UNKNOWN = "UNKNOWN";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int MIN_WINDOW_HOURS = 1;
    private static final int MAX_WINDOW_HOURS = 168;
    private static final int MIN_PERIOD_DAYS = 1;
    private static final int MAX_PERIOD_DAYS = 30;

    private final ConsoleDashboardQueryMapper repository;
    private final TenantIdResolver tenantGuard;
    private final ConsoleQueryCacheService cacheService;

    public ConsoleDashboardQueryService(
            ConsoleDashboardQueryMapper repository,
            TenantIdResolver tenantGuard,
            ConsoleQueryCacheService cacheService) {
        this.repository = repository;
        this.tenantGuard = tenantGuard;
        this.cacheService = cacheService;
    }

    public JobStatsView jobStats(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":job-stats:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                JobStatsView.class,
                () -> loadJobStats(resolved, days));
    }

    private JobStatsView loadJobStats(String resolved, int days) {
        Map<String, Long> byStatus = new LinkedHashMap<>();
        long total = 0L;
        for (StatusCountView row : repository.jobStatusCounts(resolved, days)) {
            long count = row.count() == null ? 0L : row.count();
            byStatus.put(row.status() == null ? UNKNOWN : row.status(), count);
            total += count;
        }
        List<DayStatusCountView> dailyTrend = repository.jobDailyTrend(resolved, days);
        return new JobStatsView(byStatus, total, dailyTrend);
    }

    public TriggerStatsView triggerStats(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":trigger-stats:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                TriggerStatsView.class,
                () -> loadTriggerStats(resolved, days));
    }

    private TriggerStatsView loadTriggerStats(String resolved, int days) {
        List<TypeCountView> typeCounts = repository.triggerTypeCounts(resolved, days);
        List<DayCountView> dailyTrend = repository.triggerDailyTrend(resolved, days);
        return new TriggerStatsView(typeCounts, dailyTrend);
    }

    public WorkerLoadView workerLoad(String tenantId) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":worker-load",
                ConsoleQueryCacheService.DASHBOARD_TTL,
                WorkerLoadView.class,
                () -> loadWorkerLoad(resolved));
    }

    private WorkerLoadView loadWorkerLoad(String resolved) {
        List<StatusCountView> statusCounts = repository.workerStatusCounts(resolved);
        List<WorkerGroupStatusCountView> workerGroupStatusCounts = repository.workerGroupStatusCounts(resolved);
        List<ActivePartitionView> activePartitions = repository.activePartitionsByWorker(resolved);
        List<WorkerCapacityView> workerCapacities = repository.workerCapacities(resolved);
        return new WorkerLoadView(statusCounts, workerGroupStatusCounts, activePartitions, workerCapacities);
    }

    public AlertTrendView alertTrend(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":alert-trend:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                AlertTrendView.class,
                () -> loadAlertTrend(resolved, days));
    }

    private AlertTrendView loadAlertTrend(String resolved, int days) {
        List<SeverityCountView> severityCounts = repository.alertSeverityCounts(resolved, days);
        List<DaySeverityCountView> dailyTrend = repository.alertDailyTrend(resolved, days);
        return new AlertTrendView(severityCounts, dailyTrend);
    }

    public List<ExecutionProgressView> executionProgress(String tenantId, String jobCode, String bizDate) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        List<ExecutionProgressView> progressRows = repository.executionProgress(resolved, jobCode, bizDate);
        return progressRows.stream()
                .map(ExecutionProgressView::withDerivedProgress)
                .toList();
    }

    public TenantUsageView tenantUsage(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":tenant-usage:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                TenantUsageView.class,
                () -> loadTenantUsage(resolved, days));
    }

    private TenantUsageView loadTenantUsage(String resolved, int days) {
        long jobDefinitionCount = nullToZero(repository.countJobDefinitions(resolved));
        long workflowDefinitionCount = nullToZero(repository.countWorkflowDefinitions(resolved));
        long fileChannelCount = nullToZero(repository.countFileChannels(resolved));
        long fileTemplateCount = nullToZero(repository.countFileTemplates(resolved));
        long recentJobInstanceCount = nullToZero(repository.countRecentJobInstances(resolved, days));
        long recentFileCount = nullToZero(repository.countRecentFiles(resolved, days));
        return new TenantUsageView(
                resolved,
                jobDefinitionCount,
                workflowDefinitionCount,
                fileChannelCount,
                fileTemplateCount,
                recentJobInstanceCount,
                recentFileCount,
                days);
    }

    private long nullToZero(Long value) {
        return value == null ? 0L : value;
    }

    public SlaReportView slaReport(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":sla-report:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                SlaReportView.class,
                () -> loadSlaReport(resolved, days));
    }

    private SlaReportView loadSlaReport(String resolved, int days) {
        List<SlaJobReportView> jobs = repository.slaJobReport(resolved, days);
        return new SlaReportView(resolved, days, jobs);
    }

    public SlaComplianceView slaCompliance(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX + ConsoleQueryCacheService.keySegment(resolved) + ":sla-compliance:" + days,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                SlaComplianceView.class,
                () -> loadSlaCompliance(resolved, days));
    }

    private SlaComplianceView loadSlaCompliance(String resolved, int days) {
        SlaStatsView stats = repository.slaStats(resolved, days);
        Long breachedCount = stats == null ? null : stats.breached();
        Long breached = breachedCount == null ? 0L : breachedCount;
        Long onTimeCount = stats == null ? null : stats.onTime();
        Long onTime = onTimeCount == null ? 0L : onTimeCount;
        Long totalWithSlaCount = stats == null ? null : stats.totalWithSla();
        Long totalWithSla = totalWithSlaCount == null ? 0L : totalWithSlaCount;
        BigDecimal avgDurationSeconds = stats == null ? null : stats.avgDurationSeconds();
        List<SlaDayView> dailyTrend = repository.slaDailyTrend(resolved, days);
        return new SlaComplianceView(breached, onTime, totalWithSla, avgDurationSeconds, dailyTrend);
    }

    public RealtimeTrendView realtimeTrends(String tenantId, int windowHours, int bucketMinutes) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        int boundedHours = Math.clamp(windowHours, MIN_WINDOW_HOURS, MAX_WINDOW_HOURS);
        // 超过 24 小时强制收敛为 60 分钟桶，避免前端一次渲染数百个点造成拥挤
        int normalizedBucket = boundedHours <= 24 && bucketMinutes <= 15 ? 15 : 60;
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX
                        + ConsoleQueryCacheService.keySegment(resolved)
                        + ":realtime-trends:"
                        + boundedHours
                        + ":"
                        + normalizedBucket,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                RealtimeTrendView.class,
                () -> loadRealtimeTrends(resolved, boundedHours, normalizedBucket));
    }

    private RealtimeTrendView loadRealtimeTrends(String resolved, int windowHours, int bucketMinutes) {
        long bucketSeconds = bucketMinutes * 60L;
        long nowEpoch = BatchDateTimeSupport.utcNow().getEpochSecond();
        long endBucketEpoch = Math.floorDiv(nowEpoch, bucketSeconds) * bucketSeconds;
        int bucketCount = Math.max(1, (int) ((windowHours * 3600L) / bucketSeconds));
        long startBucketEpoch = endBucketEpoch - (long) (bucketCount - 1) * bucketSeconds;

        Map<Instant, long[]> jobBuckets = initBucketMap(startBucketEpoch, bucketSeconds, bucketCount, 4);
        fillJobBuckets(jobBuckets, repository.jobBucketTrend(resolved, windowHours, bucketMinutes));
        Map<Instant, long[]> alertBuckets = initBucketMap(startBucketEpoch, bucketSeconds, bucketCount, 3);
        fillAlertBuckets(alertBuckets, repository.alertBucketTrend(resolved, windowHours, bucketMinutes));
        Map<Instant, long[]> slaBuckets = initBucketMap(startBucketEpoch, bucketSeconds, bucketCount, 2);
        fillSlaBuckets(slaBuckets, repository.slaBucketTrend(resolved, windowHours, bucketMinutes));

        return new RealtimeTrendView(
                windowHours,
                bucketMinutes,
                toJobBucketViews(jobBuckets),
                toAlertBucketViews(alertBuckets),
                toSlaBucketViews(slaBuckets));
    }

    private void fillJobBuckets(Map<Instant, long[]> jobBuckets, List<BucketStatusCountView> rows) {
        for (BucketStatusCountView row : rows) {
            if (row.bucketStart() == null) {
                continue;
            }
            long[] counts = jobBuckets.get(row.bucketStart());
            if (counts == null) {
                continue;
            }
            long count = nullToZero(row.count());
            JobInstanceStatus status = JobInstanceStatus.fromCodeOrNull(row.status());
            if (status == null) {
                counts[3] += count;
                continue;
            }
            BatchLifecycleStatus lifecycle = status.lifecycle();
            if (lifecycle == BatchLifecycleStatus.SUCCESS) {
                counts[0] += count;
            } else if (lifecycle == BatchLifecycleStatus.FAILED) {
                counts[2] += count;
            } else if (lifecycle == BatchLifecycleStatus.RUNNING
                    || lifecycle == BatchLifecycleStatus.READY
                    || lifecycle == BatchLifecycleStatus.WAITING
                    || lifecycle == BatchLifecycleStatus.CREATED) {
                counts[1] += count;
            } else {
                counts[3] += count;
            }
        }
    }

    private void fillAlertBuckets(Map<Instant, long[]> alertBuckets, List<BucketSeverityCountView> rows) {
        for (BucketSeverityCountView row : rows) {
            if (row.bucketStart() == null) {
                continue;
            }
            long[] counts = alertBuckets.get(row.bucketStart());
            if (counts == null) {
                continue;
            }
            long count = nullToZero(row.count());
            String severity = row.severity() == null ? "" : row.severity().toUpperCase(Locale.ROOT);
            if ("CRITICAL".equals(severity) || "ERROR".equals(severity) || "P0".equals(severity)) {
                counts[0] += count;
            } else if ("WARN".equals(severity) || "WARNING".equals(severity) || "P1".equals(severity)) {
                counts[1] += count;
            } else {
                counts[2] += count;
            }
        }
    }

    private void fillSlaBuckets(Map<Instant, long[]> slaBuckets, List<SlaBucketView> rows) {
        for (SlaBucketView row : rows) {
            if (row.bucketStart() == null) {
                continue;
            }
            long[] counts = slaBuckets.get(row.bucketStart());
            if (counts == null) {
                continue;
            }
            counts[0] += nullToZero(row.onTime());
            counts[1] += nullToZero(row.breached());
        }
    }

    private List<RealtimeTrendView.JobBucketView> toJobBucketViews(Map<Instant, long[]> jobBuckets) {
        List<RealtimeTrendView.JobBucketView> jobs = new ArrayList<>(jobBuckets.size());
        for (Map.Entry<Instant, long[]> entry : jobBuckets.entrySet()) {
            long[] values = entry.getValue();
            jobs.add(new RealtimeTrendView.JobBucketView(entry.getKey(), values[0], values[1], values[2], values[3]));
        }
        return jobs;
    }

    private List<RealtimeTrendView.AlertBucketView> toAlertBucketViews(Map<Instant, long[]> alertBuckets) {
        List<RealtimeTrendView.AlertBucketView> alerts = new ArrayList<>(alertBuckets.size());
        for (Map.Entry<Instant, long[]> entry : alertBuckets.entrySet()) {
            long[] values = entry.getValue();
            alerts.add(new RealtimeTrendView.AlertBucketView(entry.getKey(), values[0], values[1], values[2]));
        }
        return alerts;
    }

    private List<RealtimeTrendView.SlaBucketCountView> toSlaBucketViews(Map<Instant, long[]> slaBuckets) {
        List<RealtimeTrendView.SlaBucketCountView> sla = new ArrayList<>(slaBuckets.size());
        for (Map.Entry<Instant, long[]> entry : slaBuckets.entrySet()) {
            long[] values = entry.getValue();
            sla.add(new RealtimeTrendView.SlaBucketCountView(entry.getKey(), values[0], values[1]));
        }
        return sla;
    }

    private Map<Instant, long[]> initBucketMap(long startBucketEpoch, long bucketSeconds, int bucketCount, int slots) {
        Map<Instant, long[]> map = new LinkedHashMap<>(bucketCount);
        for (int i = 0; i < bucketCount; i++) {
            map.put(Instant.ofEpochSecond(startBucketEpoch + i * bucketSeconds), new long[slots]);
        }
        return map;
    }

    public PeriodComparisonView periodComparison(String tenantId, int days) {
        String resolved = tenantGuard.resolveTenant(tenantId);
        int boundedDays = Math.clamp(days, MIN_PERIOD_DAYS, MAX_PERIOD_DAYS);
        return cacheService.getOrLoad(
                DASHBOARD_CACHE_PREFIX
                        + ConsoleQueryCacheService.keySegment(resolved)
                        + ":period-comparison:"
                        + boundedDays,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                PeriodComparisonView.class,
                () -> loadPeriodComparison(resolved, boundedDays));
    }

    private PeriodComparisonView loadPeriodComparison(String resolved, int days) {
        JobPeriodComparisonRowView jobRow = repository.jobPeriodComparison(resolved, days);
        AlertPeriodComparisonRowView alertRow = repository.alertPeriodComparison(resolved, days);

        long curTotal = jobRow == null ? 0L : nullToZero(jobRow.currentTotal());
        long prevTotal = jobRow == null ? 0L : nullToZero(jobRow.previousTotal());
        long curFailed = jobRow == null ? 0L : nullToZero(jobRow.currentFailed());
        long prevFailed = jobRow == null ? 0L : nullToZero(jobRow.previousFailed());
        long curAlert = alertRow == null ? 0L : nullToZero(alertRow.currentTotal());
        long prevAlert = alertRow == null ? 0L : nullToZero(alertRow.previousTotal());
        long curBreached = jobRow == null ? 0L : nullToZero(jobRow.currentSlaBreached());
        long prevBreached = jobRow == null ? 0L : nullToZero(jobRow.previousSlaBreached());
        long curOnTime = jobRow == null ? 0L : nullToZero(jobRow.currentSlaOnTime());
        long prevOnTime = jobRow == null ? 0L : nullToZero(jobRow.previousSlaOnTime());
        long curSlaTotal = jobRow == null ? 0L : nullToZero(jobRow.currentSlaTotal());
        long prevSlaTotal = jobRow == null ? 0L : nullToZero(jobRow.previousSlaTotal());

        return new PeriodComparisonView(
                days,
                buildDelta(curTotal, prevTotal),
                buildDelta(curFailed, prevFailed),
                buildDelta(curAlert, prevAlert),
                buildDelta(curBreached, prevBreached),
                buildRateDelta(curOnTime, curSlaTotal, prevOnTime, prevSlaTotal));
    }

    private PeriodComparisonView.MetricDeltaView buildDelta(long current, long previous) {
        long delta = current - previous;
        BigDecimal deltaPercent = previous <= 0L
                ? null
                : BigDecimal.valueOf(delta)
                        .multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(previous), 1, RoundingMode.HALF_UP);
        return new PeriodComparisonView.MetricDeltaView(current, previous, delta, deltaPercent);
    }

    private PeriodComparisonView.RateDeltaView buildRateDelta(
            long curOnTime, long curTotal, long prevOnTime, long prevTotal) {
        BigDecimal curRate = curTotal <= 0L
                ? null
                : BigDecimal.valueOf(curOnTime)
                        .multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(curTotal), 1, RoundingMode.HALF_UP);
        BigDecimal prevRate = prevTotal <= 0L
                ? null
                : BigDecimal.valueOf(prevOnTime)
                        .multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(prevTotal), 1, RoundingMode.HALF_UP);
        BigDecimal deltaPoints = (curRate == null || prevRate == null)
                ? null
                : curRate.subtract(prevRate).setScale(1, RoundingMode.HALF_UP);
        return new PeriodComparisonView.RateDeltaView(curRate, prevRate, deltaPoints);
    }
}
