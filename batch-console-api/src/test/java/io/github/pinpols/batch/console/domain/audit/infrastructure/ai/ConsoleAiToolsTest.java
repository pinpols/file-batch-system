package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobExecutionLogQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayWindowResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobExecutionLogResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.application.contract.response.ConsoleAlertEventResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleClusterDiagnosticResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleShedLockStatusResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleTerminalChildrenHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleWorkerConsistencyResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowExecutionProgressResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleTraceSnapshotResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleTraceTimelineItem;

@ExtendWith(MockitoExtension.class)
@DisplayName("AI 工具集:租户绑定、只读查询与结果渲染")
class ConsoleAiToolsTest {

    private static final String TENANT = "tenant-1";

    @Mock
    private ConsoleQueryApplicationService queryService;

    @Mock
    private ConsoleClusterDiagnosticService diagnosticService;

    @Mock
    private WorkflowExecutionQueryService workflowExecutionQueryService;

    private ConsoleAiTools tools() {
        return new ConsoleAiTools(TENANT, queryService, diagnosticService, 10);
    }

    private ConsoleJobInstanceResponse instance(Long id, String status, String failureClass) {
        return ConsoleJobInstanceResponse.builder()
                .id(id)
                .tenantId(TENANT)
                .jobCode("JOB_A")
                .instanceNo("INST-1")
                .triggerType("MANUAL")
                .instanceStatus(status)
                .batchNo("B1")
                .operatorId("op")
                .rerunFlag(false)
                .retryFlag(false)
                .traceId("trace-1")
                .resultSummary("boom")
                .startedAt(Instant.now())
                .finishedAt(Instant.now())
                .dryRun(false)
                .failureClass(failureClass)
                .build();
    }

    @Test
    @DisplayName("作业实例工具:渲染状态与失败分类,并按当前租户查询")
    void shouldRenderStatusAndBindTenant_whenGettingJobInstance() {
        when(queryService.jobInstance(TENANT, 42L)).thenReturn(instance(42L, "FAILED", "DOWNSTREAM_ERROR"));

        String out = tools().getJobInstance(42L);

        assertThat(out)
                .contains("objectRef=JOB_INST_REF")
                .contains("status=FAILED")
                .contains("DOWNSTREAM_ERROR")
                .doesNotContain("JOB_A")
                .doesNotContain("INST-1")
                .doesNotContain("trace-1")
                .doesNotContain("boom");
        // 租户由构造绑定,模型只传了 id —— 查询强制限定当前租户
        verify(queryService).jobInstance(TENANT, 42L);
    }

    @Test
    @DisplayName("作业实例工具:实例不存在时返回未找到提示")
    void shouldReturnNotFoundMessage_whenJobInstanceMissing() {
        when(queryService.jobInstance(TENANT, 99L)).thenReturn(null);
        assertThat(tools().getJobInstance(99L)).contains("未找到").contains("99");
    }

    @Test
    @DisplayName("执行日志工具:渲染日志内容,并按当前租户与实例查询")
    void shouldBindTenantAndInstance_whenGettingExecutionLogs() {
        PageResponse<ConsoleJobExecutionLogResponse> page = new PageResponse<>(
                1,
                1,
                10,
                List.of(ConsoleJobExecutionLogResponse.builder()
                        .id(1L)
                        .tenantId(TENANT)
                        .jobInstanceId(42L)
                        .jobPartitionId(7L)
                        .logLevel("ERROR")
                        .logType("EXEC")
                        .traceId("trace-1")
                        .message("NPE at line 10")
                        .detailRef(null)
                        .extraJson(null)
                        .createdAt(Instant.now())
                        .build()));
        when(queryService.jobExecutionLogs(any())).thenReturn(page);

        String out = tools().getJobExecutionLogs(42L);

        assertThat(out).contains("ERROR").contains("NPE at line 10");
        ArgumentCaptor<JobExecutionLogQueryRequest> captor = ArgumentCaptor.forClass(JobExecutionLogQueryRequest.class);
        verify(queryService).jobExecutionLogs(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(captor.getValue().getJobInstanceId()).isEqualTo(42L);
    }

    @Test
    @DisplayName("失败列表工具:按当前租户与失败状态筛选,并渲染结果")
    void shouldFilterByTenantAndFailedStatus_whenListingRecentFailures() {
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(1, 1, 10, List.of(instance(7L, "FAILED", "TIMEOUT"))));

        String out = tools().listRecentFailedJobInstances();

        assertThat(out)
                .contains("ref=JOB_INST_REF_1")
                .contains("TIMEOUT")
                .doesNotContain("id=7")
                .doesNotContain("JOB_A");
        ArgumentCaptor<JobInstanceQueryRequest> captor = ArgumentCaptor.forClass(JobInstanceQueryRequest.class);
        verify(queryService).jobInstances(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(captor.getValue().getInstanceStatus()).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("集群诊断工具:渲染健康状态,并按当前租户诊断")
    void shouldRenderHealthAndBindTenant_whenGettingClusterDiagnostics() {
        when(diagnosticService.diagnose(TENANT))
                .thenReturn(new ConsoleClusterDiagnosticResponse(
                        new ConsoleShedLockStatusResponse(3, 1L, List.of()),
                        ConsoleWorkerConsistencyResponse.builder()
                                .healthy(false)
                                .onlineWorkers(2L)
                                .staleOnlineWorkers(1L)
                                .runningInstances(5L)
                                .workerGroups(List.of())
                                .build(),
                        new ConsoleOutboxHealthResponse(0L, null, 0L, List.of(), true),
                        new ConsoleTerminalChildrenHealthResponse(0L, true)));

        String out = tools().getClusterDiagnostics();

        assertThat(out)
                .contains("ShedLock")
                .contains("totalLocks=3")
                .contains("Worker")
                .contains("healthy=false")
                .contains("staleOnlineWorkers=1")
                .contains("Outbox")
                .contains("terminal");
        // 租户由构造绑定,模型不传租户 —— 诊断强制限定当前租户
        verify(diagnosticService).diagnose(TENANT);
    }

    @Test
    @DisplayName("集群诊断工具:诊断结果为空时仍返回非空文本")
    void shouldReturnNonBlankOutput_whenClusterDiagnosticsEmpty() {
        when(diagnosticService.diagnose(TENANT)).thenReturn(null);
        assertThat(tools().getClusterDiagnostics()).isNotBlank();
    }

    @Test
    @DisplayName("实例诊断工具:按当前租户只读诊断,并渲染问题与建议")
    void shouldUseTenantBoundDiagnostic_whenDiagnosingInstance() {
        var instance = ConsoleInstanceDiagnosisResponse.InstanceSummary.builder()
                .id(42L)
                .instanceStatus("RUNNING")
                .build();
        var summary = new ConsoleInstanceDiagnosisResponse.DiagnosisSummary(List.of(), List.of(), List.of(), 2L);
        var finding = new ConsoleInstanceDiagnosisResponse.Finding(
                "WARN", "TASK_STALE", "task heartbeat is stale", List.of("检查 worker 日志"), Map.of());
        var response = new ConsoleInstanceDiagnosisResponse(TENANT, 42L, false, instance, summary, List.of(finding));
        when(diagnosticService.instanceDiagnosis(TENANT, 42L)).thenReturn(response);

        String output = tools().diagnoseJobInstance(42L);

        assertThat(output)
                .contains("objectRef=JOB_INST_REF")
                .doesNotContain("jobInstanceId=42")
                .contains("healthy=false")
                .contains("TASK_STALE")
                .contains("检查 worker 日志");
        verify(diagnosticService).instanceDiagnosis(TENANT, 42L);
    }

    private ConsoleAlertEventResponse alert(
            Long id, String alertType, String severity, String status, Integer occurrenceCount) {
        return ConsoleAlertEventResponse.builder()
                .id(id)
                .tenantId(TENANT)
                .serviceName("orchestrator")
                .alertType(alertType)
                .severity(severity)
                .title(alertType + " title")
                .detailJson("{}")
                .dedupFingerprint("fp-" + id)
                .occurrenceCount(occurrenceCount)
                .firstSeenAt(Instant.now())
                .lastSeenAt(Instant.now())
                .traceId("trace-" + id)
                .status(status)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    @Test
    @DisplayName("未处理告警工具:按当前租户与未处理状态查询,并渲染结果")
    void shouldBindTenantAndOpenStatus_whenGettingOpenAlerts() {
        when(queryService.alertEvents(any()))
                .thenReturn(
                        new PageResponse<>(1, 1, 10, List.of(alert(5L, "JOB_SLA_VIOLATION", "CRITICAL", "OPEN", 7))));

        String out = tools().getOpenAlerts();

        assertThat(out)
                .contains("alertRef=ALERT_REF")
                .contains("JOB_SLA_VIOLATION")
                .contains("CRITICAL")
                .contains("occurrenceCount=7")
                .doesNotContain("id=5");
        ArgumentCaptor<AlertEventQueryRequest> captor = ArgumentCaptor.forClass(AlertEventQueryRequest.class);
        verify(queryService).alertEvents(captor.capture());
        // 租户由构造绑定,模型不传租户;强制只读当前租户的 OPEN 告警
        assertThat(captor.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(captor.getValue().getStatus()).isEqualTo("OPEN");
    }

    @Test
    @DisplayName("未处理告警工具:无数据时返回空结果提示")
    void shouldReturnEmptyMessage_whenNoOpenAlerts() {
        when(queryService.alertEvents(any())).thenReturn(new PageResponse<>(0, 1, 10, List.of()));
        assertThat(tools().getOpenAlerts()).contains("无").contains("OPEN");
    }

    @Test
    @DisplayName("最近告警工具:按当前租户查询,且不附加状态过滤")
    void shouldBindTenantWithoutStatusFilter_whenGettingRecentAlerts() {
        when(queryService.alertEvents(any()))
                .thenReturn(
                        new PageResponse<>(1, 1, 10, List.of(alert(9L, "ASSET_FRESHNESS_STALE", "WARN", "ACKED", 2))));

        String out = tools().getRecentAlerts();

        assertThat(out)
                .contains("alertRef=ALERT_REF")
                .contains("ASSET_FRESHNESS_STALE")
                .contains("status=ACKED")
                .doesNotContain("id=9");
        ArgumentCaptor<AlertEventQueryRequest> captor = ArgumentCaptor.forClass(AlertEventQueryRequest.class);
        verify(queryService).alertEvents(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(captor.getValue().getStatus()).isNull();
    }

    @Test
    @DisplayName("工作流进度工具:按当前租户渲染节点状态与错误信息")
    void shouldRenderWorkflowRunProgress_whenServiceAvailable() {
        ConsoleAiTools wfTools =
                new ConsoleAiTools(TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10);
        WorkflowExecutionProgressResponse progress = WorkflowExecutionProgressResponse.builder()
                .workflowRunId(88L)
                .tenantId(TENANT)
                .runStatus("FAILED")
                .bizDate(LocalDate.of(2026, 12, 10))
                .generatedAt(Instant.parse("2026-12-11T00:00:00Z"))
                .nodes(List.of(WorkflowExecutionProgressResponse.NodeProgress.builder()
                        .nodeCode("settle")
                        .nodeName("清算")
                        .nodeStatus("FAILED")
                        .jobInstanceStatus("FAILED")
                        .jobInstanceId(301L)
                        .errorCode("ERR_TIMEOUT")
                        .build()))
                .build();
        when(workflowExecutionQueryService.progress(TENANT, 88L)).thenReturn(progress);

        String out = wfTools.getWorkflowRunProgress(88L);

        assertThat(out)
                .contains("objectRef=WF_RUN_REF")
                .contains("nodeRef=NODE_REF")
                .contains("ERR_TIMEOUT")
                .doesNotContain("workflowRunId=88")
                .doesNotContain("settle")
                .doesNotContain("清算");
        verify(workflowExecutionQueryService).progress(TENANT, 88L);
    }

    @Test
    @DisplayName("工作流进度工具:服务未注入或实例不存在时返回可读提示")
    void shouldReturnFallbackMessage_whenWorkflowServiceUnavailableOrMissing() {
        assertThat(tools().getWorkflowRunProgress(1L)).contains("不可用");

        ConsoleAiTools wfTools =
                new ConsoleAiTools(TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10);
        when(workflowExecutionQueryService.progress(TENANT, 99L)).thenReturn(null);
        assertThat(wfTools.getWorkflowRunProgress(99L)).contains("未找到").contains("99");
    }

    @Test
    @DisplayName("绑定流式阶段监听器后，各诊断工具调用均上报结构化 TOOL_CALL 事件")
    void shouldEmitToolCallStatusEvents_whenStatusListenerAttached() {
        ConsoleAiTools wfTools =
                new ConsoleAiTools(TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10);
        List<ConsoleAiApplicationService.StreamStatus> events = new ArrayList<>();
        wfTools.attachStatusListener(events::add);

        when(workflowExecutionQueryService.progress(TENANT, 88L)).thenReturn(null);
        when(queryService.jobInstance(TENANT, 12L)).thenReturn(null);
        when(queryService.jobExecutionLogs(any())).thenReturn(new PageResponse<>(0, 1, 10, List.of()));
        when(queryService.jobInstances(any())).thenReturn(new PageResponse<>(0, 1, 10, List.of()));
        when(queryService.alertEvents(any())).thenReturn(new PageResponse<>(0, 1, 10, List.of()));
        when(diagnosticService.diagnose(TENANT)).thenReturn(null);
        when(diagnosticService.instanceDiagnosis(TENANT, 12L)).thenReturn(null);

        wfTools.getWorkflowRunProgress(88L);
        wfTools.getJobInstance(12L);
        wfTools.getJobExecutionLogs(12L);
        wfTools.listRecentFailedJobInstances();
        wfTools.getClusterDiagnostics();
        wfTools.diagnoseJobInstance(12L);
        wfTools.getOpenAlerts();
        wfTools.getRecentAlerts();

        assertThat(events)
                .containsExactly(
                        new ConsoleAiApplicationService.StreamStatus(
                                "TOOL_CALL", "getWorkflowRunProgress", "WORKFLOW_RUN", "88"),
                        new ConsoleAiApplicationService.StreamStatus(
                                "TOOL_CALL", "getJobInstance", "JOB_INSTANCE", "12"),
                        new ConsoleAiApplicationService.StreamStatus(
                                "TOOL_CALL", "getJobExecutionLogs", "JOB_INSTANCE", "12"),
                        new ConsoleAiApplicationService.StreamStatus(
                                "TOOL_CALL", "listRecentFailedJobInstances", null, null),
                        new ConsoleAiApplicationService.StreamStatus("TOOL_CALL", "getClusterDiagnostics", null, null),
                        new ConsoleAiApplicationService.StreamStatus(
                                "TOOL_CALL", "diagnoseJobInstance", "JOB_INSTANCE", "12"),
                        new ConsoleAiApplicationService.StreamStatus("TOOL_CALL", "getOpenAlerts", null, null),
                        new ConsoleAiApplicationService.StreamStatus("TOOL_CALL", "getRecentAlerts", null, null));
    }

    @Test
    @DisplayName("全链路检索工具:按当前租户聚合 traceSnapshot 并渲染实例与时间线")
    void shouldSearchByTraceIdWithinBoundTenant() {
        ConsoleTraceSnapshotResponse snapshot = ConsoleTraceSnapshotResponse.builder()
                .traceId("trace-xyz-123")
                .jobInstances(List.of(instance(77L, "FAILED", "DOWNSTREAM_ERROR")))
                .workflowRuns(List.of())
                .workflowNodeRuns(List.of())
                .files(List.of())
                .filePipelines(List.of())
                .auditLogs(List.of())
                .operationAudits(List.of())
                .executionLogs(List.of())
                .outboxDeliveries(List.of())
                .alerts(List.of())
                .deadLetters(List.of())
                .timeline(List.of(new ConsoleTraceTimelineItem(
                        "JOB", "INSTANCE_FAILED", 77L, "FAILED", "downstream timeout", Instant.now(), "trace-xyz-123")))
                .truncatedDomains(List.of())
                .build();
        when(queryService.traceSnapshot(TENANT, "trace-xyz-123")).thenReturn(snapshot);

        String out = tools().searchByTraceId("trace-xyz-123");

        assertThat(out)
                .contains("traceRef=TRACE_REF")
                .contains("jobRef=JOB_INST_REF")
                .contains("downstream timeout")
                .doesNotContain("trace-xyz-123")
                .doesNotContain("jobInstanceId=77");
        verify(queryService).traceSnapshot(TENANT, "trace-xyz-123");
    }

    @Test
    @DisplayName("批次日与队列水位工具:按当前租户拉取近期批次日、窗口冻结态与排队分布")
    void shouldRenderBatchDayAndQueueSnapshotWithinBoundTenant() {
        ConsoleBatchDayResponse day = ConsoleBatchDayResponse.builder()
                .bizDate(LocalDate.of(2026, 12, 11))
                .dayStatus("OPEN")
                .slaStatus("ON_TRACK")
                .totalJobCount(12)
                .successJobCount(9)
                .failedJobCount(1)
                .inFlightJobCount(2)
                .lateCount(0)
                .build();
        when(queryService.batchDays(any(BatchDayQueryRequest.class)))
                .thenReturn(new PageResponse<>(1, 1, 5, List.of(day)));
        when(queryService.batchDayWindow(any(), any()))
                .thenReturn(new ConsoleBatchDayWindowResponse(
                        LocalDate.of(2026, 12, 11),
                        "OPEN",
                        Instant.parse("2026-12-11T16:00:00Z"),
                        Instant.parse("2026-12-11T18:00:00Z"),
                        Instant.parse("2026-12-11T11:00:00Z"),
                        18000L,
                        null,
                        List.of(),
                        List.of(),
                        false));
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(2, 1, 10, List.of(instance(1L, "WAITING", null))));

        String out = tools().getBatchDayAndQueueSnapshot("");

        assertThat(out)
                .contains("calendar=DEFAULT")
                .contains("bizDate=2026-12-11")
                .contains("dayStatus=OPEN")
                .contains("frozen=false")
                .contains("状态 WAITING 总数=2");
        ArgumentCaptor<BatchDayQueryRequest> captor = ArgumentCaptor.forClass(BatchDayQueryRequest.class);
        verify(queryService).batchDays(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(captor.getValue().getCalendarCode()).isEqualTo("DEFAULT");
    }

    @Test
    @DisplayName("非管理员角色调用集群与实例诊断工具时被拒绝且零调用诊断服务")
    void shouldDenyDiagnosticToolsWithoutCallingService_whenNonAdmin() {
        ConsoleAiTools auditorTools = new ConsoleAiTools(TENANT, queryService, diagnosticService, 10, false);

        String clusterOut = auditorTools.getClusterDiagnostics();
        String instanceOut = auditorTools.diagnoseJobInstance(42L);

        assertThat(clusterOut).contains("无权").contains("ROLE_ADMIN");
        assertThat(instanceOut).contains("无权").contains("ROLE_ADMIN");
        verifyNoInteractions(diagnosticService);
    }

    @Test
    @DisplayName("管理员角色调用集群与实例诊断工具时正常放行")
    void shouldAllowDiagnosticTools_whenAdminAuthorized() {
        ConsoleAiTools adminTools = new ConsoleAiTools(TENANT, queryService, diagnosticService, 10, true);
        when(diagnosticService.diagnose(TENANT)).thenReturn(null);
        when(diagnosticService.instanceDiagnosis(TENANT, 42L)).thenReturn(null);

        assertThat(adminTools.getClusterDiagnostics()).contains("集群诊断");
        assertThat(adminTools.diagnoseJobInstance(42L)).contains("objectRef=JOB_INST_REF");
        verify(diagnosticService).diagnose(TENANT);
        verify(diagnosticService).instanceDiagnosis(TENANT, 42L);
    }

    @Test
    @DisplayName("执行日志渲染在截断前执行脱敏，阻断凭据与个人敏感信息入模")
    void shouldRedactSensitiveSecretsAndPii_whenRenderingExecutionLogs() {
        PageResponse<ConsoleJobExecutionLogResponse> page = new PageResponse<>(
                1,
                1,
                10,
                List.of(ConsoleJobExecutionLogResponse.builder()
                        .id(2L)
                        .tenantId(TENANT)
                        .jobInstanceId(42L)
                        .jobPartitionId(9L)
                        .logLevel("ERROR")
                        .logType("EXEC")
                        .traceId("trace-sec-1")
                        .message("Failed auth Bearer secret_token_123456 password=TopSecret!99 "
                                + "jdbc:postgresql://svc:DbPass!88@db.internal:5432/batch phone=13812345678")
                        .createdAt(Instant.now())
                        .build()));
        when(queryService.jobExecutionLogs(any())).thenReturn(page);

        String out = tools().getJobExecutionLogs(42L);

        assertThat(out)
                .doesNotContain("secret_token_123456")
                .doesNotContain("TopSecret!99")
                .doesNotContain("DbPass!88")
                .doesNotContain("13812345678")
                .contains("[REDACTED_SECRET]")
                .contains("[REDACTED_PII]");
    }

    @Test
    @DisplayName("工具返回摘要超长时按 maxOutputChars 确定性裁剪并追加标记")
    void shouldBoundOversizedToolOutputToConfiguredMaxChars() {
        ConsoleAiTools boundedTools = new ConsoleAiTools(
                TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10, true, 420);
        List<ConsoleJobExecutionLogResponse> longLogs = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            longLogs.add(ConsoleJobExecutionLogResponse.builder()
                    .id((long) i)
                    .tenantId(TENANT)
                    .jobInstanceId(42L)
                    .jobPartitionId((long) i)
                    .logLevel("ERROR")
                    .logType("EXEC")
                    .traceId("trace-budget-" + i)
                    .message("batch step failure detail #" + i + " " + "x".repeat(200))
                    .createdAt(Instant.parse("2026-12-13T08:00:00Z"))
                    .build());
        }
        when(queryService.jobExecutionLogs(any())).thenReturn(new PageResponse<>(10, 1, 10, longLogs));

        String boundedLogOut = boundedTools.getJobExecutionLogs(42L);

        assertThat(boundedLogOut.length()).isLessThanOrEqualTo(420);
        assertThat(boundedLogOut).endsWith(ConsoleAiRetrievalPolicy.TOOL_OUTPUT_TRUNCATED_MARKER);

        List<ConsoleJobInstanceResponse> failedList = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            failedList.add(instance((long) i, "FAILED", "DOWNSTREAM_ERROR_" + i));
        }
        when(queryService.jobInstances(any())).thenReturn(new PageResponse<>(10, 1, 10, failedList));

        String boundedListOut = boundedTools.listRecentFailedJobInstances();

        assertThat(boundedListOut.length()).isLessThanOrEqualTo(420);
        assertThat(boundedListOut).endsWith(ConsoleAiRetrievalPolicy.TOOL_OUTPUT_TRUNCATED_MARKER);
    }

    @Test
    @DisplayName("NOT_FOUND 业务异常在只读工具内被捕获为安全文本且计入调用遥测，不穿透导致整轮降级")
    void shouldConvertNotFoundBizExceptionToSafeBoundedText() {
        ConsoleAiTools toolSet =
                new ConsoleAiTools(TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10, true);
        when(queryService.jobInstance(TENANT, 404L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "job instance not found"));
        when(workflowExecutionQueryService.progress(TENANT, 405L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "workflow run not found"));
        when(diagnosticService.instanceDiagnosis(TENANT, 406L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "instance diagnosis not found"));

        String jobOut = toolSet.getJobInstance(404L);
        String wfOut = toolSet.getWorkflowRunProgress(405L);
        String diagOut = toolSet.diagnoseJobInstance(406L);

        assertThat(jobOut).contains("未找到");
        assertThat(wfOut).contains("未找到");
        assertThat(diagOut).contains("objectRef=JOB_INST_REF").doesNotContain("406");
        assertThat(toolSet.invokedToolCount()).isEqualTo(3);
        assertThat(toolSet.recordedToolOutputs()).hasSize(3);
    }

    @Test
    @DisplayName("工作流进度与集群诊断的早退分支（无权限/服务未装配/无数据）全部经 boundOutput 计入遥测")
    void shouldCountAndRecordEarlyReturnBranchesInToolTelemetry() {
        ConsoleAiTools nonAdminTools = new ConsoleAiTools(TENANT, queryService, diagnosticService, null, 10, false);

        String wfUnavailable = nonAdminTools.getWorkflowRunProgress(10L);
        String clusterDenied = nonAdminTools.getClusterDiagnostics();

        assertThat(wfUnavailable).contains("不可用");
        assertThat(clusterDenied).contains("无权访问");
        assertThat(nonAdminTools.invokedToolCount()).isEqualTo(2);
        assertThat(nonAdminTools.recordedToolOutputs()).hasSize(2);

        ConsoleAiTools missingDiagTools = new ConsoleAiTools(TENANT, queryService, null, null, 10, true);
        assertThat(missingDiagTools.getClusterDiagnostics()).contains("不可用");
        assertThat(missingDiagTools.invokedToolCount()).isEqualTo(1);
        assertThat(missingDiagTools.recordedToolOutputs()).hasSize(1);

        ConsoleAiTools emptyResultTools =
                new ConsoleAiTools(TENANT, queryService, diagnosticService, workflowExecutionQueryService, 10, true);
        when(workflowExecutionQueryService.progress(TENANT, 11L)).thenReturn(null);
        when(diagnosticService.diagnose(TENANT)).thenReturn(null);
        assertThat(emptyResultTools.getWorkflowRunProgress(11L)).contains("未找到");
        assertThat(emptyResultTools.getClusterDiagnostics()).contains("无数据");
        assertThat(emptyResultTools.invokedToolCount()).isEqualTo(2);
        assertThat(emptyResultTools.recordedToolOutputs()).hasSize(2);

        emptyResultTools.resetTelemetry();
        assertThat(emptyResultTools.invokedToolCount()).isZero();
        assertThat(emptyResultTools.recordedToolOutputs()).isEmpty();
    }

    @Test
    @DisplayName("实例诊断输出使用 JOB_INST_REF 代号并对 suggestedActions 执行敏感信息脱敏")
    void shouldRedactSuggestedActionsAndUseAliasInDiagnoseJobInstance() {
        var instance = ConsoleInstanceDiagnosisResponse.InstanceSummary.builder()
                .id(7788L)
                .instanceStatus("FAILED")
                .build();
        var summary = new ConsoleInstanceDiagnosisResponse.DiagnosisSummary(List.of(), List.of(), List.of(), 1L);
        var finding = new ConsoleInstanceDiagnosisResponse.Finding(
                "ERROR",
                "AUTH_FAILED",
                "token Bearer secret_msg_123456 failed",
                List.of("检查凭据 password=SuperSecret!99 并联系 13812345678"),
                Map.of());
        when(diagnosticService.instanceDiagnosis(TENANT, 7788L))
                .thenReturn(new ConsoleInstanceDiagnosisResponse(
                        TENANT, 7788L, false, instance, summary, List.of(finding)));

        String output = tools().diagnoseJobInstance(7788L);

        assertThat(output)
                .contains("objectRef=JOB_INST_REF")
                .doesNotContain("7788")
                .doesNotContain("secret_msg_123456")
                .doesNotContain("SuperSecret!99")
                .doesNotContain("13812345678")
                .contains("[REDACTED_SECRET]")
                .contains("[REDACTED_PII]");
    }
}
