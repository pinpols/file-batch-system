package io.github.pinpols.batch.console.application.ops;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.enums.FileDispatchStatus;
import io.github.pinpols.batch.common.enums.FileReceiptStatus;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.WorkerRegistryStatus;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.domain.file.mapper.FileDispatchRecordMapper;
import io.github.pinpols.batch.console.domain.file.query.FileDispatchRecordQuery;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.job.view.OpenBatchDayWindowView;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.ops.application.IntakeDigestEstimator;
import io.github.pinpols.batch.console.domain.ops.application.IntakeDigestEstimator.DigestAssessment;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse.IntakeDigestSummary;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

/**
 * {@link ConsoleOpsSummaryPort} 的默认实现：聚合多表计数形成运维摘要。
 *
 * <p>P1(2026-05-23 audit):{@link #summary} 内有 9 条独立 count 查询,原本无 tx 包裹, 多次走连接池可能跨多个隐式自动提交连接,read
 * 一致性无法保证。统一加 {@code @Transactional(readOnly = true)} 让全部查询在同一只读事务中,Spring 同时会路由到 readonly
 * 数据源(read-replica)。 (合并为单 SQL 用 FILTER (WHERE ...) 是更优做法,不属本批范围。)
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DefaultConsoleOpsApplicationService implements ConsoleOpsSummaryPort {

    private final TenantIdResolver tenantGuard;
    private final ApprovalCommandMapper approvalCommandMapper;
    private final JobInstanceMapper jobInstanceMapper;
    private final WorkerRegistryMapper workerRegistryMapper;
    private final OutboxRetryLogMapper outboxRetryLogMapper;
    private final OutboxDeliveryLogMapper outboxDeliveryLogMapper;
    private final AlertEventMapper alertEventMapper;
    private final FileDispatchRecordMapper fileDispatchRecordMapper;
    private final BatchDayMapper batchDayMapper;
    private final BatchTimezoneProvider timezoneProvider;
    private final ConsoleQueryCacheService cacheService;

    /** 按租户聚合运维摘要指标。 */
    @Override
    public ConsoleOpsSummaryResponse summary(String tenantId) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        return cacheService.getOrLoad(
                "dashboard:" + ConsoleQueryCacheService.keySegment(resolvedTenantId) + ":summary",
                ConsoleQueryCacheService.DASHBOARD_TTL,
                ConsoleOpsSummaryResponse.class,
                () -> loadSummary(resolvedTenantId));
    }

    private ConsoleOpsSummaryResponse loadSummary(String resolvedTenantId) {
        long pendingApprovals = approvalCommandMapper.countByStatus(resolvedTenantId, "PENDING");

        long openAlerts = alertEventMapper.countByStatus(resolvedTenantId, "OPEN");
        long criticalAlerts = alertEventMapper.countBySeverityAndStatus(resolvedTenantId, "CRITICAL", "OPEN");
        AlertMetrics alerts = new AlertMetrics(openAlerts, criticalAlerts);

        Instant nowUtc = BatchDateTimeSupport.utcNow();
        OpenBatchDayWindowView openWindow = batchDayMapper.selectLatestOpenWindow(resolvedTenantId);
        long openBatchDayCount = batchDayMapper.countOpenBatchDays(resolvedTenantId);
        LocalDate activeBizDate = openWindow != null && openWindow.bizDate() != null
                ? openWindow.bizDate()
                : nowUtc.atZone(timezoneProvider.defaultZone()).toLocalDate();
        List<String> allStatusCodes = Arrays.stream(JobInstanceStatus.values())
                .map(JobInstanceStatus::code)
                .toList();
        long instantiatedJobsOnBizDate =
                jobInstanceMapper.countByStatusesOnBizDate(resolvedTenantId, activeBizDate, allStatusCodes);
        long uninstantiatedPlannedJobs =
                batchDayMapper.countUninstantiatedScheduledOccurrences(resolvedTenantId, activeBizDate);
        long bizDateTotalJobs = instantiatedJobsOnBizDate + uninstantiatedPlannedJobs;
        long succeededPendingEffective =
                jobInstanceMapper.countSucceededPendingEffectiveOnBizDate(resolvedTenantId, activeBizDate);
        long completedEffective = jobInstanceMapper.countCompletedEffectiveOnBizDate(resolvedTenantId, activeBizDate);
        long runningJobs =
                jobInstanceMapper.countByStatuses(resolvedTenantId, List.of(JobInstanceStatus.RUNNING.code()));
        long notStartedJobs = jobInstanceMapper.countByStatusesOnBizDate(
                resolvedTenantId,
                activeBizDate,
                List.of(JobInstanceStatus.CREATED.code(), JobInstanceStatus.READY.code()));
        long waitingJobs = jobInstanceMapper.countByStatusesOnBizDate(
                resolvedTenantId, activeBizDate, List.of(JobInstanceStatus.WAITING.code()));
        long failedJobs = jobInstanceMapper.countByStatuses(
                resolvedTenantId, List.of(JobInstanceStatus.FAILED.code(), JobInstanceStatus.PARTIAL_FAILED.code()));
        long slaBreaches = jobInstanceMapper.countSlaBreaches(
                resolvedTenantId,
                List.of(
                        JobInstanceStatus.CREATED.code(),
                        JobInstanceStatus.WAITING.code(),
                        JobInstanceStatus.READY.code(),
                        JobInstanceStatus.RUNNING.code(),
                        JobInstanceStatus.PARTIAL_FAILED.code()));
        JobMetrics jobs = new JobMetrics(
                activeBizDate,
                bizDateTotalJobs,
                uninstantiatedPlannedJobs,
                openBatchDayCount,
                succeededPendingEffective,
                completedEffective,
                runningJobs,
                notStartedJobs,
                waitingJobs,
                failedJobs,
                slaBreaches);

        long onlineWorkers = workerRegistryMapper.countByStatus(resolvedTenantId, WorkerRegistryStatus.ONLINE.code());
        long drainingWorkers =
                workerRegistryMapper.countByStatus(resolvedTenantId, WorkerRegistryStatus.DRAINING.code());
        long offlineWorkers = workerRegistryMapper.countByStatus(resolvedTenantId, WorkerRegistryStatus.OFFLINE.code());
        long decommissionedWorkers =
                workerRegistryMapper.countByStatus(resolvedTenantId, WorkerRegistryStatus.DECOMMISSIONED.code());
        WorkerMetrics workers =
                new WorkerMetrics(onlineWorkers, drainingWorkers, offlineWorkers + decommissionedWorkers);

        long outboxRetryBacklog =
                outboxRetryLogMapper.countByStatuses(resolvedTenantId, List.of("WAITING", "RUNNING", "FAILED"));
        long outboxDeliveryFailures = outboxDeliveryLogMapper.countByStatus(resolvedTenantId, "FAILED");
        OutboxMetrics outbox = new OutboxMetrics(outboxRetryBacklog, outboxDeliveryFailures);

        long sentPendingReceiptCount =
                fileDispatchRecordMapper.countByQuery(FileDispatchRecordQuery.ofDispatchAndReceiptStatus(
                        resolvedTenantId, FileDispatchStatus.SENT.code(), FileReceiptStatus.PENDING.code()));

        long onlineMaxConcurrentSlots =
                workerRegistryMapper.sumMaxConcurrentByStatus(resolvedTenantId, WorkerRegistryStatus.ONLINE.code());
        Double recentAvgSeconds =
                jobInstanceMapper.selectRecentAvgDurationSeconds(resolvedTenantId, nowUtc.minus(Duration.ofDays(7)));
        boolean usedDefaultAvgDuration =
                recentAvgSeconds == null || !Double.isFinite(recentAvgSeconds) || recentAvgSeconds <= 0.0;
        boolean usedDefaultCutoff = openWindow == null || openWindow.cutoffAt() == null;
        int avgJobMinutes = resolveAvgJobMinutes(recentAvgSeconds);
        int minutesToCutoff = resolveMinutesToCutoff(nowUtc, openWindow);
        int backlogCount = (int) Math.min(Integer.MAX_VALUE, runningJobs + notStartedJobs + waitingJobs);
        int maxSlots = (int) Math.min(Integer.MAX_VALUE, onlineMaxConcurrentSlots);
        DigestAssessment digest = IntakeDigestEstimator.assess(backlogCount, maxSlots, avgJobMinutes, minutesToCutoff);
        IntakeDigestSummary intakeDigest = new IntakeDigestSummary(
                digest.level().name(),
                digest.backlogCount(),
                digest.estimatedDrainMinutes(),
                digest.minutesToCutoff(),
                digest.pressurePct(),
                digest.suggestBackpressureReview(),
                avgJobMinutes,
                usedDefaultAvgDuration,
                usedDefaultCutoff,
                maxSlots);

        OpsSummaryMetrics metrics = new OpsSummaryMetrics(
                pendingApprovals, alerts, jobs, workers, outbox, sentPendingReceiptCount, intakeDigest);
        return toResponse(resolvedTenantId, metrics);
    }

    private int resolveAvgJobMinutes(Double recentAvgSeconds) {
        if (recentAvgSeconds == null || !Double.isFinite(recentAvgSeconds) || recentAvgSeconds <= 0.0) {
            return 2;
        }
        return Math.max(1, (int) Math.ceil(recentAvgSeconds / 60.0));
    }

    private int resolveMinutesToCutoff(Instant nowUtc, OpenBatchDayWindowView openWindow) {
        if (openWindow != null && openWindow.cutoffAt() != null) {
            long diffSeconds = Duration.between(nowUtc, openWindow.cutoffAt()).getSeconds();
            return (int) Math.max(0L, diffSeconds / 60L);
        }
        ZonedDateTime now = nowUtc.atZone(timezoneProvider.defaultZone());
        ZonedDateTime cutoff = now.with(LocalTime.of(23, 0));
        long diffSeconds = Duration.between(now, cutoff).getSeconds();
        return (int) Math.max(0L, diffSeconds / 60L);
    }

    private ConsoleOpsSummaryResponse toResponse(String tenantId, OpsSummaryMetrics metrics) {
        return ConsoleOpsSummaryResponse.builder()
                .tenantId(tenantId)
                .pendingApprovals(metrics.pendingApprovals())
                .openAlerts(metrics.alerts().openAlerts())
                .criticalAlerts(metrics.alerts().criticalAlerts())
                .runningJobs(metrics.jobs().runningJobs())
                .notStartedJobs(metrics.jobs().notStartedJobs())
                .waitingJobs(metrics.jobs().waitingJobs())
                .failedJobs(metrics.jobs().failedJobs())
                .slaBreaches(metrics.jobs().slaBreaches())
                .onlineWorkers(metrics.workers().onlineWorkers())
                .drainingWorkers(metrics.workers().drainingWorkers())
                .offlineWorkers(metrics.workers().offlineWorkers())
                .outboxRetryBacklog(metrics.outbox().outboxRetryBacklog())
                .outboxDeliveryFailures(metrics.outbox().outboxDeliveryFailures())
                .sentPendingReceiptCount(metrics.sentPendingReceiptCount())
                .activeBizDate(metrics.jobs().activeBizDate())
                .bizDateTotalJobs(metrics.jobs().bizDateTotalJobs())
                .uninstantiatedPlannedJobs(metrics.jobs().uninstantiatedPlannedJobs())
                .openBatchDayCount(metrics.jobs().openBatchDayCount())
                .succeededPendingEffective(metrics.jobs().succeededPendingEffective())
                .completedEffective(metrics.jobs().completedEffective())
                .intakeDigest(metrics.intakeDigest())
                .build();
    }

    private record OpsSummaryMetrics(
            long pendingApprovals,
            AlertMetrics alerts,
            JobMetrics jobs,
            WorkerMetrics workers,
            OutboxMetrics outbox,
            long sentPendingReceiptCount,
            IntakeDigestSummary intakeDigest) {}

    private record AlertMetrics(long openAlerts, long criticalAlerts) {}

    private record JobMetrics(
            LocalDate activeBizDate,
            long bizDateTotalJobs,
            long uninstantiatedPlannedJobs,
            long openBatchDayCount,
            long succeededPendingEffective,
            long completedEffective,
            long runningJobs,
            long notStartedJobs,
            long waitingJobs,
            long failedJobs,
            long slaBreaches) {}

    private record WorkerMetrics(long onlineWorkers, long drainingWorkers, long offlineWorkers) {}

    private record OutboxMetrics(long outboxRetryBacklog, long outboxDeliveryFailures) {}
}
