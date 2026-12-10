package io.github.pinpols.batch.console.domain.observability.web;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConfigChangeLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConfigReleaseQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConsoleReportExportQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.SecretVersionQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.application.reporting.ConsoleReportExcelExportApplicationService;
import io.github.pinpols.batch.console.domain.observability.application.ConsoleReportExcelApplicationService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.support.web.ConsoleExcelDownloadResponse;

import jakarta.validation.Valid;

/** 控制台报表 Excel 导出 REST：配置、审计、调度快照、Worker、Outbox 等。 */
@RestController
@Validated
@RequestMapping("/api/console/reports/excel")
@PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
@RequiredArgsConstructor
public class ConsoleReportExcelController {

    private final ConsoleReportExcelApplicationService applicationService;
    private final ConsoleReportExcelExportApplicationService reportExportService;

    /** 导出配置发布单 Excel。 */
    @GetMapping("/config-releases")
    public ResponseEntity<StreamingResponseBody> configReleases(@ModelAttribute ConfigReleaseQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportConfigReleases(request));
    }

    /** 导出密钥版本 Excel。 */
    @GetMapping("/secrets")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public ResponseEntity<StreamingResponseBody> secrets(@ModelAttribute SecretVersionQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportSecretVersions(request));
    }

    /** 导出配置变更日志 Excel。 */
    @GetMapping("/change-logs")
    public ResponseEntity<StreamingResponseBody> configChangeLogs(@ModelAttribute ConfigChangeLogQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportConfigChangeLogs(request));
    }

    /** 导出审计日志 Excel。 */
    @GetMapping("/audits")
    public ResponseEntity<StreamingResponseBody> audits(@Valid @ModelAttribute AuditLogQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportAuditLogs(request));
    }

    /** 导出调度快照 Excel。 */
    @GetMapping("/scheduler-snapshot")
    public ResponseEntity<StreamingResponseBody> schedulerSnapshot(@RequestParam("tenantId") String tenantId) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportSchedulerSnapshot(tenantId));
    }

    /** 导出调度快照历史 Excel。 */
    @GetMapping("/scheduler-history")
    public ResponseEntity<StreamingResponseBody> schedulerHistory(
            @RequestParam("tenantId") String tenantId, @RequestParam(value = "limit", defaultValue = "20") int limit) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportSchedulerSnapshotHistory(tenantId, limit));
    }

    /** 导出 Worker 列表 Excel。 */
    @GetMapping("/workers")
    public ResponseEntity<StreamingResponseBody> workers(@Valid @ModelAttribute WorkerRegistryQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportWorkers(request));
    }

    /** 导出 Outbox 重试日志 Excel。 */
    @GetMapping("/outbox-retries")
    public ResponseEntity<StreamingResponseBody> outboxRetries(
            @Valid @ModelAttribute OutboxRetryLogQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportOutboxRetries(request));
    }

    /** 导出 Outbox 投递日志 Excel。 */
    @GetMapping("/outbox-deliveries")
    public ResponseEntity<StreamingResponseBody> outboxDeliveries(
            @Valid @ModelAttribute OutboxDeliveryLogQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(applicationService.exportOutboxDeliveries(request));
    }

    /** 导出作业运行实例明细 Excel。 */
    @GetMapping("/job-instances")
    public ResponseEntity<StreamingResponseBody> jobInstances(
            @Valid @ModelAttribute ConsoleReportExportQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(reportExportService.exportJobInstances(request));
    }

    /** 导出工作流运行明细 Excel。 */
    @GetMapping("/workflow-runs")
    public ResponseEntity<StreamingResponseBody> workflowRuns(
            @Valid @ModelAttribute ConsoleReportExportQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(reportExportService.exportWorkflowRuns(request));
    }

    /** 导出控制台用户操作审计日志 Excel。 */
    @GetMapping("/operation-audits")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public ResponseEntity<StreamingResponseBody> operationAudits(
            @Valid @ModelAttribute ConsoleReportExportQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(reportExportService.exportOperationAudits(request));
    }

    /** 导出告警事件明细 Excel。 */
    @GetMapping("/alerts")
    public ResponseEntity<StreamingResponseBody> alerts(
            @Valid @ModelAttribute ConsoleReportExportQueryRequest request) {
        return ConsoleExcelDownloadResponse.from(reportExportService.exportAlertEvents(request));
    }
}
