package io.github.pinpols.batch.console.domain.ops.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.enums.FileDispatchStatus;
import io.github.pinpols.batch.common.enums.FileReceiptStatus;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.WorkerRegistryStatus;
import io.github.pinpols.batch.console.application.ops.DefaultConsoleOpsApplicationService;
import io.github.pinpols.batch.console.domain.file.mapper.FileDispatchRecordMapper;
import io.github.pinpols.batch.console.domain.file.query.FileDispatchRecordQuery;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.job.view.OpenBatchDayWindowView;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

@DisplayName("运维概览聚合:按租户分别统计审批, 告警, 作业, Worker 与投递积压计数")
class DefaultConsoleOpsApplicationServiceTest {

    @Test
    @DisplayName("租户维度汇总:各来源计数原样进入概览响应, 待审批与告警等字段逐一对应")
    void shouldAggregateOpsSummaryByTenant() {
        ConsoleTenantGuard tenantGuard = mock(ConsoleTenantGuard.class);
        ApprovalCommandMapper approvalCommandMapper = mock(ApprovalCommandMapper.class);
        JobInstanceMapper jobInstanceMapper = mock(JobInstanceMapper.class);
        WorkerRegistryMapper workerRegistryMapper = mock(WorkerRegistryMapper.class);
        OutboxRetryLogMapper outboxRetryLogMapper = mock(OutboxRetryLogMapper.class);
        OutboxDeliveryLogMapper outboxDeliveryLogMapper = mock(OutboxDeliveryLogMapper.class);
        AlertEventMapper alertEventMapper = mock(AlertEventMapper.class);
        FileDispatchRecordMapper fileDispatchRecordMapper = mock(FileDispatchRecordMapper.class);
        BatchDayMapper batchDayMapper = mock(BatchDayMapper.class);
        LocalDate tenantBizDate = LocalDate.of(2026, 12, 18);
        when(batchDayMapper.selectLatestOpenWindow("tenant-a"))
                .thenReturn(
                        new OpenBatchDayWindowView(tenantBizDate, Instant.now().plusSeconds(3600)));
        BatchTimezoneProvider timezoneProvider = mock(BatchTimezoneProvider.class);
        when(timezoneProvider.defaultZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        ConsoleQueryCacheService cacheService = mock(ConsoleQueryCacheService.class);

        when(tenantGuard.resolveTenant("tenant-a")).thenReturn("tenant-a");
        when(cacheService.getOrLoad(anyString(), any(), eq(ConsoleOpsSummaryResponse.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(3)).get());
        when(approvalCommandMapper.countByStatus("tenant-a", "PENDING")).thenReturn(4L);
        when(alertEventMapper.countByStatus("tenant-a", "OPEN")).thenReturn(6L);
        when(alertEventMapper.countBySeverityAndStatus("tenant-a", "CRITICAL", "OPEN"))
                .thenReturn(2L);
        when(jobInstanceMapper.countByStatuses("tenant-a", List.of(JobInstanceStatus.RUNNING.code())))
                .thenReturn(7L);
        when(batchDayMapper.countOpenBatchDays("tenant-a")).thenReturn(2L);
        when(batchDayMapper.countUninstantiatedScheduledOccurrences("tenant-a", tenantBizDate))
                .thenReturn(20L);
        when(jobInstanceMapper.countByStatusesOnBizDate(
                        "tenant-a",
                        tenantBizDate,
                        Arrays.stream(JobInstanceStatus.values())
                                .map(JobInstanceStatus::code)
                                .toList()))
                .thenReturn(80L);
        when(jobInstanceMapper.countSucceededPendingEffectiveOnBizDate("tenant-a", tenantBizDate))
                .thenReturn(2L);
        when(jobInstanceMapper.countCompletedEffectiveOnBizDate("tenant-a", tenantBizDate))
                .thenReturn(55L);
        when(jobInstanceMapper.countByStatusesOnBizDate(
                        "tenant-a",
                        tenantBizDate,
                        List.of(JobInstanceStatus.CREATED.code(), JobInstanceStatus.READY.code())))
                .thenReturn(12L);
        when(jobInstanceMapper.countByStatusesOnBizDate(
                        "tenant-a", tenantBizDate, List.of(JobInstanceStatus.WAITING.code())))
                .thenReturn(4L);
        when(jobInstanceMapper.selectRecentAvgDurationSeconds(eq("tenant-a"), any()))
                .thenReturn(300.0);
        when(workerRegistryMapper.sumMaxConcurrentByStatus("tenant-a", WorkerRegistryStatus.ONLINE.code()))
                .thenReturn(36L);
        when(fileDispatchRecordMapper.countByQuery(FileDispatchRecordQuery.ofDispatchAndReceiptStatus(
                        "tenant-a", FileDispatchStatus.SENT.code(), FileReceiptStatus.PENDING.code())))
                .thenReturn(2L);
        when(jobInstanceMapper.countByStatuses(
                        "tenant-a", List.of(JobInstanceStatus.FAILED.code(), JobInstanceStatus.PARTIAL_FAILED.code())))
                .thenReturn(3L);
        when(jobInstanceMapper.countSlaBreaches(
                        "tenant-a",
                        List.of(
                                JobInstanceStatus.CREATED.code(),
                                JobInstanceStatus.WAITING.code(),
                                JobInstanceStatus.READY.code(),
                                JobInstanceStatus.RUNNING.code(),
                                JobInstanceStatus.PARTIAL_FAILED.code())))
                .thenReturn(5L);
        when(workerRegistryMapper.countByStatus("tenant-a", WorkerRegistryStatus.ONLINE.code()))
                .thenReturn(9L);
        when(workerRegistryMapper.countByStatus("tenant-a", WorkerRegistryStatus.DRAINING.code()))
                .thenReturn(1L);
        when(workerRegistryMapper.countByStatus("tenant-a", WorkerRegistryStatus.OFFLINE.code()))
                .thenReturn(2L);
        when(workerRegistryMapper.countByStatus("tenant-a", WorkerRegistryStatus.DECOMMISSIONED.code()))
                .thenReturn(1L);
        when(outboxRetryLogMapper.countByStatuses("tenant-a", List.of("WAITING", "RUNNING", "FAILED")))
                .thenReturn(11L);
        when(outboxDeliveryLogMapper.countByStatus("tenant-a", "FAILED")).thenReturn(13L);

        DefaultConsoleOpsApplicationService service = new DefaultConsoleOpsApplicationService(
                tenantGuard,
                approvalCommandMapper,
                jobInstanceMapper,
                workerRegistryMapper,
                outboxRetryLogMapper,
                outboxDeliveryLogMapper,
                alertEventMapper,
                fileDispatchRecordMapper,
                batchDayMapper,
                timezoneProvider,
                cacheService);

        ConsoleOpsSummaryResponse response = service.summary("tenant-a");

        assertThat(response.tenantId()).isEqualTo("tenant-a");
        assertThat(response.pendingApprovals()).isEqualTo(4L);
        assertThat(response.openAlerts()).isEqualTo(6L);
        assertThat(response.criticalAlerts()).isEqualTo(2L);
        assertThat(response.runningJobs()).isEqualTo(7L);
        assertThat(response.notStartedJobs()).isEqualTo(12L);
        assertThat(response.waitingJobs()).isEqualTo(4L);
        assertThat(response.failedJobs()).isEqualTo(3L);
        assertThat(response.slaBreaches()).isEqualTo(5L);
        assertThat(response.onlineWorkers()).isEqualTo(9L);
        assertThat(response.drainingWorkers()).isEqualTo(1L);
        assertThat(response.offlineWorkers()).isEqualTo(3L);
        assertThat(response.outboxRetryBacklog()).isEqualTo(11L);
        assertThat(response.outboxDeliveryFailures()).isEqualTo(13L);
        assertThat(response.sentPendingReceiptCount()).isEqualTo(2L);
        assertThat(response.activeBizDate()).isEqualTo(tenantBizDate);
        assertThat(response.bizDateTotalJobs()).isEqualTo(100L);
        assertThat(response.uninstantiatedPlannedJobs()).isEqualTo(20L);
        assertThat(response.openBatchDayCount()).isEqualTo(2L);
        assertThat(response.succeededPendingEffective()).isEqualTo(2L);
        assertThat(response.completedEffective()).isEqualTo(55L);
        assertThat(response.intakeDigest()).isNotNull();
        assertThat(response.intakeDigest().backlogCount()).isEqualTo(23);
        assertThat(response.intakeDigest().avgJobMinutes()).isEqualTo(5);
        assertThat(response.intakeDigest().usedDefaultAvgDuration()).isFalse();
        assertThat(response.intakeDigest().usedDefaultCutoff()).isFalse();
        assertThat(response.intakeDigest().onlineMaxConcurrentSlots()).isEqualTo(36);
    }
}
