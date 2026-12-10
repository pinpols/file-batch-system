package io.github.pinpols.batch.console.domain.observability.web;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.domain.observability.service.ConsoleDashboardQueryService;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.ActivePartitionView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DayCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DayStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.ExecutionProgressView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.JobStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.PeriodComparisonView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.RealtimeTrendView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.StatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TenantUsageView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TriggerStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TypeCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerCapacityView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerGroupStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerLoadView;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/** P2: ConsoleDashboardController 8 个端点透传 tenantId + days 参数到 query service。 */
@DisplayName("看板查询接口:租户与天数参数透传及统计视图返回")
@ExtendWith(MockitoExtension.class)
class ConsoleDashboardControllerTest {

    @Mock
    private ConsoleDashboardQueryService service;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);
        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleDashboardController(service, responseFactory))
                .setControllerAdvice(exceptionHandler)
                .build();
    }

    @Test
    @DisplayName("作业统计:未传天数参数时默认统计近 7 天,并返回总数与每日趋势")
    void shouldDefaultToSevenDays_whenJobStatsDaysAbsent() throws Exception {
        when(service.jobStats("ta", 7))
                .thenReturn(new JobStatsView(
                        Map.of("SUCCESS", 8L, "FAILED", 2L),
                        10L,
                        List.of(new DayStatusCountView(LocalDate.of(2026, 5, 20), "SUCCESS", 8L))));
        mockMvc.perform(get("/api/console/dashboard/job-stats").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(10))
                .andExpect(jsonPath("$.data.byStatus.SUCCESS").value(8))
                .andExpect(jsonPath("$.data.dailyTrend[0].status").value("SUCCESS"));
        verify(service).jobStats("ta", 7);
    }

    @Test
    @DisplayName("触发统计:按请求传入的天数统计,并返回触发类型分布")
    void shouldUseCustomDays_whenTriggerStatsDaysGiven() throws Exception {
        when(service.triggerStats("ta", 30))
                .thenReturn(new TriggerStatsView(
                        List.of(new TypeCountView("CRON", 100L)),
                        List.of(new DayCountView(LocalDate.of(2026, 5, 20), 100L))));
        mockMvc.perform(get("/api/console/dashboard/trigger-stats")
                        .param("tenantId", "ta")
                        .param("days", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byTriggerType[0].type").value("CRON"))
                .andExpect(jsonPath("$.data.byTriggerType[0].count").value(100));
        verify(service).triggerStats("ta", 30);
    }

    @Test
    @DisplayName("Worker 负载:按租户返回在线状态、分组统计、活跃分区与槽位容量水位")
    void shouldReturnWorkerLoad_whenTenantGiven() throws Exception {
        when(service.workerLoad("ta"))
                .thenReturn(new WorkerLoadView(
                        List.of(new StatusCountView("ONLINE", 3L)),
                        List.of(new WorkerGroupStatusCountView("default", "ONLINE", 3L)),
                        List.of(new ActivePartitionView("w-1", 5L)),
                        List.of(new WorkerCapacityView("w-1", "default", "ONLINE", 3, 4))));
        mockMvc.perform(get("/api/console/dashboard/worker-load").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.byStatus[0].status").value("ONLINE"))
                .andExpect(jsonPath("$.data.activePartitionsByWorker[0].workerCode")
                        .value("w-1"))
                .andExpect(jsonPath("$.data.workerCapacities[0].maxConcurrent").value(4))
                .andExpect(jsonPath("$.data.workerCapacities[0].utilizationPercent")
                        .value(75.0))
                .andExpect(
                        jsonPath("$.data.capacitySummary.onlineMaxConcurrent").value(4))
                .andExpect(jsonPath("$.data.capacitySummary.utilizationPercent").value(75.0));
    }

    @Test
    @DisplayName("执行进度:按作业编码与业务日期查询,并返回进度百分比")
    void shouldRequireJobCodeAndBizDate_whenQueryingExecutionProgress() throws Exception {
        when(service.executionProgress("ta", "JOB_A", "2026-05-20"))
                .thenReturn(List.of(
                        new ExecutionProgressView(9L, "JOB_A", "INS-9", "RUNNING", 4, 2, 0, null, null, 2, 50L)));
        mockMvc.perform(get("/api/console/dashboard/execution-progress")
                        .param("tenantId", "ta")
                        .param("jobCode", "JOB_A")
                        .param("bizDate", "2026-05-20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].instanceStatus").value("RUNNING"))
                .andExpect(jsonPath("$.data[0].progressPercent").value(50));
        verify(service).executionProgress("ta", "JOB_A", "2026-05-20");
    }

    @Test
    @DisplayName("租户用量:未传天数参数时默认统计近 30 天,并返回作业定义数")
    void shouldDefaultToThirtyDays_whenTenantUsageDaysAbsent() throws Exception {
        when(service.tenantUsage("ta", 30)).thenReturn(new TenantUsageView("ta", 12L, 0L, 0L, 0L, 0L, 0L, 30));
        mockMvc.perform(get("/api/console/dashboard/tenant-usage").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.jobDefinitions").value(12))
                .andExpect(jsonPath("$.data.periodDays").value(30));
        verify(service).tenantUsage("ta", 30);
    }

    @Test
    @DisplayName("实时分桶趋势:默认按 24 小时 60 分钟分桶,并返回作业、告警与 SLA 序列")
    void shouldReturnRealtimeTrends_whenRequested() throws Exception {
        Instant bucket = Instant.parse("2026-12-10T04:00:00Z");
        when(service.realtimeTrends("ta", 6, 15))
                .thenReturn(new RealtimeTrendView(
                        6,
                        15,
                        List.of(new RealtimeTrendView.JobBucketView(bucket, 5L, 2L, 1L, 0L)),
                        List.of(new RealtimeTrendView.AlertBucketView(bucket, 1L, 2L, 0L)),
                        List.of(new RealtimeTrendView.SlaBucketCountView(bucket, 4L, 1L))));
        mockMvc.perform(get("/api/console/dashboard/realtime-trends")
                        .param("tenantId", "ta")
                        .param("windowHours", "6")
                        .param("bucketMinutes", "15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.windowHours").value(6))
                .andExpect(jsonPath("$.data.bucketMinutes").value(15))
                .andExpect(jsonPath("$.data.jobs[0].succeeded").value(5))
                .andExpect(jsonPath("$.data.alerts[0].critical").value(1))
                .andExpect(jsonPath("$.data.sla[0].onTime").value(4));
        verify(service).realtimeTrends("ta", 6, 15);
    }

    @Test
    @DisplayName("周期对比:默认对比今日与昨日并返回增减幅与达标率差值")
    void shouldReturnPeriodComparison_whenRequested() throws Exception {
        when(service.periodComparison("ta", 1))
                .thenReturn(new PeriodComparisonView(
                        1,
                        new PeriodComparisonView.MetricDeltaView(24L, 20L, 4L, BigDecimal.valueOf(20.0)),
                        new PeriodComparisonView.MetricDeltaView(1L, 2L, -1L, BigDecimal.valueOf(-50.0)),
                        new PeriodComparisonView.MetricDeltaView(3L, 3L, 0L, BigDecimal.ZERO),
                        new PeriodComparisonView.MetricDeltaView(0L, 1L, -1L, BigDecimal.valueOf(-100.0)),
                        new PeriodComparisonView.RateDeltaView(
                                BigDecimal.valueOf(98.5), BigDecimal.valueOf(96.0), BigDecimal.valueOf(2.5))));
        mockMvc.perform(get("/api/console/dashboard/period-comparison").param("tenantId", "ta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodDays").value(1))
                .andExpect(jsonPath("$.data.jobTotal.delta").value(4))
                .andExpect(jsonPath("$.data.jobTotal.deltaPercent").value(20.0))
                .andExpect(jsonPath("$.data.slaAttainmentRate.deltaPoints").value(2.5));
        verify(service).periodComparison("ta", 1);
    }
}
