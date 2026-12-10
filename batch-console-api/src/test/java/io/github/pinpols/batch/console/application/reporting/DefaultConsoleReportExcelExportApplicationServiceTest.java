package io.github.pinpols.batch.console.application.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.query.ConsoleReportExportQueryRequest;
import io.github.pinpols.batch.console.application.contract.response.ExcelDownload;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.OperationAuditQueryService;
import io.github.pinpols.batch.console.domain.audit.application.contract.query.OperationAuditQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.observability.application.ConsoleReportExcelApplicationService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowRunQueryRequest;

@DisplayName("报表导出应用服务: 通用查询参数映射与各上下文查询委派")
class DefaultConsoleReportExcelExportApplicationServiceTest {

    private final ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
    private final OperationAuditQueryService auditService = mock(OperationAuditQueryService.class);
    private final ConsoleReportExcelApplicationService excelService = mock(ConsoleReportExcelApplicationService.class);
    private final DefaultConsoleReportExcelExportApplicationService service =
            new DefaultConsoleReportExcelExportApplicationService(queryService, auditService, excelService);

    @Test
    @DisplayName("作业实例与告警事件导出映射日期范围并输出对应 sheet")
    void shouldExportJobInstancesAndAlerts() {
        ConsoleReportExportQueryRequest request = request("2026-12-01", "2026-12-10");
        when(queryService.jobInstances(any())).thenReturn(new PageResponse<>(0L, 1, 20, List.of()));
        when(queryService.alertEvents(any())).thenReturn(new PageResponse<>(0L, 1, 20, List.of()));
        when(excelService.exportTable(any(), any(), any(), anyList()))
                .thenReturn(new ExcelDownload("report.xlsx", out -> {}));

        service.exportJobInstances(request);
        service.exportAlertEvents(request);

        ArgumentCaptor<JobInstanceQueryRequest> jobs = ArgumentCaptor.forClass(JobInstanceQueryRequest.class);
        ArgumentCaptor<AlertEventQueryRequest> alerts = ArgumentCaptor.forClass(AlertEventQueryRequest.class);
        verify(queryService).jobInstances(jobs.capture());
        verify(queryService).alertEvents(alerts.capture());
        assertThat(jobs.getValue().getStartDate()).isEqualTo("2026-12-01");
        assertThat(jobs.getValue().getEndDate()).isEqualTo("2026-12-10");
        assertThat(jobs.getValue().getPageSize()).isEqualTo(500);
        assertThat(alerts.getValue().getEndDate()).isEqualTo("2026-12-10");
        verify(excelService).exportTable(eq("job_instances"), eq("job-instances"), eq("job instances"), anyList());
        verify(excelService).exportTable(eq("alert_events"), eq("alert-events"), eq("alert events"), anyList());
    }

    @Test
    @DisplayName("工作流运行与操作审计导出映射状态与时间范围")
    void shouldExportWorkflowRunsAndOperationAudits() {
        ConsoleReportExportQueryRequest request = request(null, null);
        request.setWorkflowCode("wf-a");
        request.setRunStatus("FAILED");
        when(queryService.workflowRuns(any())).thenReturn(new PageResponse<>(0L, 1, 20, List.of()));
        when(auditService.query(any())).thenReturn(new PageResponse<>(0L, 1, 20, List.of()));
        when(excelService.exportTable(any(), any(), any(), anyList()))
                .thenReturn(new ExcelDownload("report.xlsx", out -> {}));

        service.exportWorkflowRuns(request);
        service.exportOperationAudits(request);

        ArgumentCaptor<WorkflowRunQueryRequest> workflows = ArgumentCaptor.forClass(WorkflowRunQueryRequest.class);
        ArgumentCaptor<OperationAuditQueryRequest> audits = ArgumentCaptor.forClass(OperationAuditQueryRequest.class);
        verify(queryService).workflowRuns(workflows.capture());
        verify(auditService).query(audits.capture());
        assertThat(workflows.getValue().getWorkflowCode()).isEqualTo("wf-a");
        assertThat(workflows.getValue().getRunStatus()).isEqualTo("FAILED");
        verify(excelService).exportTable(eq("workflow_runs"), eq("workflow-runs"), eq("workflow runs"), anyList());
        verify(excelService)
                .exportTable(eq("operation_audits"), eq("operation-audits"), eq("operation audits"), anyList());
    }

    @Test
    @DisplayName("查询结果按字段投影为导出表格行")
    void shouldProjectResponseRows() {
        ConsoleReportExportQueryRequest request = request(null, null);
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        20,
                        List.of(ConsoleJobInstanceResponse.builder()
                                .id(1L)
                                .tenantId("t1")
                                .jobCode("job-a")
                                .build())));
        when(excelService.exportTable(any(), any(), any(), anyList()))
                .thenReturn(new ExcelDownload("job.xlsx", out -> {}));

        service.exportJobInstances(request);

        verify(excelService)
                .exportTable(
                        eq("job_instances"),
                        eq("job-instances"),
                        eq("job instances"),
                        argThat(rows ->
                                rows.size() == 1 && "job-a".equals(rows.get(0).get("jobCode"))));
    }

    private static ConsoleReportExportQueryRequest request(String startDate, String endDate) {
        ConsoleReportExportQueryRequest request = new ConsoleReportExportQueryRequest();
        request.setTenantId("t1");
        request.setPageSize(500);
        request.setStartDate(startDate);
        request.setEndDate(endDate);
        return request;
    }
}
