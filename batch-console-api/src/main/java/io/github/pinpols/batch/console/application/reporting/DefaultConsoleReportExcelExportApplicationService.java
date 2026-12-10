package io.github.pinpols.batch.console.application.reporting;

import java.beans.BeanInfo;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.query.ConsoleReportExportQueryRequest;
import io.github.pinpols.batch.console.application.contract.response.ExcelDownload;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.OperationAuditQueryService;
import io.github.pinpols.batch.console.domain.audit.application.contract.query.OperationAuditQueryRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleOperationAuditResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.query.JobInstanceQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.application.contract.response.ConsoleAlertEventResponse;
import io.github.pinpols.batch.console.domain.observability.application.ConsoleReportExcelApplicationService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;

/**
 * 报表导出应用服务：把对外暴露的通用查询参数转换成各上下文查询请求，
 * 再把查询结果投影为有序 Map 交给 observability 的 Excel 输出服务。
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleReportExcelExportApplicationService implements ConsoleReportExcelExportApplicationService {

    private final ConsoleQueryApplicationService queryApplicationService;
    private final OperationAuditQueryService operationAuditQueryService;
    private final ConsoleReportExcelApplicationService reportExcelApplicationService;

    @Override
    public ExcelDownload exportJobInstances(ConsoleReportExportQueryRequest request) {
        JobInstanceQueryRequest query = new JobInstanceQueryRequest();
        query.setTenantId(request.getTenantId());
        query.setPageNo(request.getPageNo());
        query.setPageSize(request.getPageSize());
        query.setStartDate(request.getStartDate());
        query.setEndDate(request.getEndDate());
        PageResponse<ConsoleJobInstanceResponse> page = queryApplicationService.jobInstances(query);
        List<ConsoleJobInstanceResponse> rows = page.items();
        List<Map<String, Object>> tableRows = toRows(rows);
        return reportExcelApplicationService.exportTable("job_instances", "job-instances", "job instances", tableRows);
    }

    @Override
    public ExcelDownload exportWorkflowRuns(ConsoleReportExportQueryRequest request) {
        WorkflowRunQueryRequest query = new WorkflowRunQueryRequest();
        query.setTenantId(request.getTenantId());
        query.setPageNo(request.getPageNo());
        query.setPageSize(request.getPageSize());
        query.setWorkflowCode(request.getWorkflowCode());
        query.setRunStatus(request.getRunStatus());
        PageResponse<ConsoleWorkflowRunResponse> page = queryApplicationService.workflowRuns(query);
        List<ConsoleWorkflowRunResponse> rows = page.items();
        List<Map<String, Object>> tableRows = toRows(rows);
        return reportExcelApplicationService.exportTable("workflow_runs", "workflow-runs", "workflow runs", tableRows);
    }

    @Override
    public ExcelDownload exportOperationAudits(ConsoleReportExportQueryRequest request) {
        OperationAuditQueryRequest query = new OperationAuditQueryRequest();
        query.setTenantId(request.getTenantId());
        query.setPageNo(request.getPageNo());
        query.setPageSize(request.getPageSize());
        query.setStartTime(request.getStartTime());
        query.setEndTime(request.getEndTime());
        PageResponse<ConsoleOperationAuditResponse> page = operationAuditQueryService.query(query);
        List<ConsoleOperationAuditResponse> rows = page.items();
        List<Map<String, Object>> tableRows = toRows(rows);
        return reportExcelApplicationService.exportTable(
                "operation_audits", "operation-audits", "operation audits", tableRows);
    }

    @Override
    public ExcelDownload exportAlertEvents(ConsoleReportExportQueryRequest request) {
        AlertEventQueryRequest query = new AlertEventQueryRequest();
        query.setTenantId(request.getTenantId());
        query.setPageNo(request.getPageNo());
        query.setPageSize(request.getPageSize());
        query.setStartDate(request.getStartDate());
        query.setEndDate(request.getEndDate());
        PageResponse<ConsoleAlertEventResponse> page = queryApplicationService.alertEvents(query);
        List<ConsoleAlertEventResponse> rows = page.items();
        List<Map<String, Object>> tableRows = toRows(rows);
        return reportExcelApplicationService.exportTable("alert_events", "alert-events", "alert events", tableRows);
    }

    private static List<Map<String, Object>> toRows(List<?> rows) {
        if (EmptyValues.isEmpty(rows)) {
            return List.of();
        }
        List<Map<String, Object>> values = new ArrayList<>(rows.size());
        for (Object row : rows) {
            values.add(toRow(row));
        }
        return values;
    }

    private static Map<String, Object> toRow(Object row) {
        try {
            if (row.getClass().isRecord()) {
                Map<String, Object> recordValues = new LinkedHashMap<>();
                for (RecordComponent component : row.getClass().getRecordComponents()) {
                    recordValues.put(
                            component.getName(), component.getAccessor().invoke(row));
                }
                return recordValues;
            }
            BeanInfo beanInfo = Introspector.getBeanInfo(row.getClass(), Object.class);
            Map<String, Object> values = new LinkedHashMap<>();
            for (PropertyDescriptor descriptor : beanInfo.getPropertyDescriptors()) {
                if (descriptor.getReadMethod() == null) {
                    continue;
                }
                values.put(descriptor.getName(), descriptor.getReadMethod().invoke(row));
            }
            return values;
        } catch (IntrospectionException | ReflectiveOperationException exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    ResultCode.SYSTEM_ERROR.detailKey(),
                    exception,
                    "导出报表行转换失败:" + exception.getMessage());
        }
    }
}
