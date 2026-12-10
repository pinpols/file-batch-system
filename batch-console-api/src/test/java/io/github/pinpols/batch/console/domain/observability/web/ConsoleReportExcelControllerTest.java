package io.github.pinpols.batch.console.domain.observability.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.pinpols.batch.console.application.contract.response.ExcelDownload;
import io.github.pinpols.batch.console.application.reporting.ConsoleReportExcelExportApplicationService;
import io.github.pinpols.batch.console.domain.observability.application.ConsoleReportExcelApplicationService;

@ExtendWith(MockitoExtension.class)
@DisplayName("报表导出接口:配置发布与调度快照的流式导出")
class ConsoleReportExcelControllerTest {

    @Mock
    private ConsoleReportExcelApplicationService reportService;

    @Mock
    private ConsoleReportExcelExportApplicationService reportExportService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ConsoleReportExcelController(reportService, reportExportService))
                .build();
    }

    @Test
    @DisplayName("导出接口:配置发布与调度快照均以流式响应返回字节内容")
    void shouldExportConfigReleasesAndSchedulerSnapshotExcel() throws Exception {
        byte[] configBytes = "config-releases".getBytes(StandardCharsets.UTF_8);
        byte[] snapshotBytes = "scheduler-snapshot".getBytes(StandardCharsets.UTF_8);
        ExcelDownload configBody = new ExcelDownload("config.xlsx", out -> out.write(configBytes));
        ExcelDownload snapshotBody = new ExcelDownload("snapshot.xlsx", out -> out.write(snapshotBytes));
        when(reportService.exportConfigReleases(any())).thenReturn(configBody);
        when(reportService.exportSchedulerSnapshot(anyString())).thenReturn(snapshotBody);

        // R2-P1-9: StreamingResponseBody 走 Spring async dispatch，MockMvc 需要先抓 async result
        // 再走 asyncDispatch 才能渲染响应体；否则 content() 为空。
        var configResult = mockMvc.perform(
                        get("/api/console/reports/excel/config-releases").param("tenantId", "t1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(configResult))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"config.xlsx\""))
                .andExpect(header().string(
                                "Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(content().bytes(configBytes));

        var snapshotResult = mockMvc.perform(
                        get("/api/console/reports/excel/scheduler-snapshot").param("tenantId", "t1"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mockMvc.perform(asyncDispatch(snapshotResult))
                .andExpect(status().isOk())
                .andExpect(content().bytes(snapshotBytes));
    }

    @Test
    @DisplayName("导出接口:作业运行、工作流运行、操作审计与告警事件均以流式响应返回字节内容")
    void shouldExportRuntimeAuditAndAlertExcel() throws Exception {
        byte[] jobBytes = "job-instances".getBytes(StandardCharsets.UTF_8);
        byte[] workflowBytes = "workflow-runs".getBytes(StandardCharsets.UTF_8);
        byte[] opAuditBytes = "operation-audits".getBytes(StandardCharsets.UTF_8);
        byte[] alertBytes = "alert-events".getBytes(StandardCharsets.UTF_8);
        when(reportExportService.exportJobInstances(any()))
                .thenReturn(new ExcelDownload("job-instances.xlsx", out -> out.write(jobBytes)));
        when(reportExportService.exportWorkflowRuns(any()))
                .thenReturn(new ExcelDownload("workflow-runs.xlsx", out -> out.write(workflowBytes)));
        when(reportExportService.exportOperationAudits(any()))
                .thenReturn(new ExcelDownload("operation-audits.xlsx", out -> out.write(opAuditBytes)));
        when(reportExportService.exportAlertEvents(any()))
                .thenReturn(new ExcelDownload("alert-events.xlsx", out -> out.write(alertBytes)));

        for (var entry : Map.of(
                        "/api/console/reports/excel/job-instances", jobBytes,
                        "/api/console/reports/excel/workflow-runs", workflowBytes,
                        "/api/console/reports/excel/operation-audits", opAuditBytes,
                        "/api/console/reports/excel/alerts", alertBytes)
                .entrySet()) {
            var mvcResult = mockMvc.perform(
                            get(entry.getKey()).param("tenantId", "t1").param("pageSize", "500"))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            mockMvc.perform(asyncDispatch(mvcResult))
                    .andExpect(status().isOk())
                    .andExpect(header().string(
                                    "Content-Type",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .andExpect(content().bytes(entry.getValue()));
        }
    }
}
