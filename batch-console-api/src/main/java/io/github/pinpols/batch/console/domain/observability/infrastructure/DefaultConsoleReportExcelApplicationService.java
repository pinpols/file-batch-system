package io.github.pinpols.batch.console.domain.observability.infrastructure;

import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.createHeaderStyle;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.createReadmeTitleStyle;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.setReadmeColumnWidth;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.setWidths;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.writeCell;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.writeHeaders;

import java.beans.BeanInfo;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConfigChangeLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ConfigReleaseQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.SecretVersionQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.application.contract.response.ExcelDownload;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigChangeLogResponse;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigReleaseResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.domain.observability.application.ConsoleReportExcelApplicationService;
import io.github.pinpols.batch.console.shared.view.ConsoleAuditLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxDeliveryLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxRetryLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleSchedulerSnapshotHistoryResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleSchedulerSnapshotResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleSecretVersionResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleWorkerRegistryResponse;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles;

/**
 * {@link io.github.pinpols.batch.console.application.ConsoleReportExcelApplicationService} 的默认实现：
 * 委托查询/配置服务取数并生成通用 Excel 行集。
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleReportExcelApplicationService implements ConsoleReportExcelApplicationService {

    private final ConsoleConfigApplicationService configApplicationService;
    private final ConsoleQueryApplicationService queryApplicationService;
    private final ConsoleOrchestratorPort orchestratorPort;
    private final BatchDateTimeSupport dateTimeSupport;

    @Override
    public ExcelDownload exportConfigReleases(ConfigReleaseQueryRequest request) {
        List<ConsoleConfigReleaseResponse> rows = configApplicationService.configReleases(request);
        return exportRows(
                "config_releases", "config-releases", "config releases", rows, ConsoleConfigReleaseResponse.class);
    }

    @Override
    public ExcelDownload exportSecretVersions(SecretVersionQueryRequest request) {
        List<ConsoleSecretVersionResponse> rows = configApplicationService.secretVersions(request);
        return exportRows(
                "secret_versions", "secret-versions", "secret versions", rows, ConsoleSecretVersionResponse.class);
    }

    @Override
    public ExcelDownload exportConfigChangeLogs(ConfigChangeLogQueryRequest request) {
        List<ConsoleConfigChangeLogResponse> rows = configApplicationService.configChangeLogs(request);
        return exportRows(
                "config_change_logs",
                "config-change-logs",
                "config change logs",
                rows,
                ConsoleConfigChangeLogResponse.class);
    }

    @Override
    public ExcelDownload exportAuditLogs(AuditLogQueryRequest request) {
        PageResponse<ConsoleAuditLogResponse> page = queryApplicationService.auditLogs(request);
        List<ConsoleAuditLogResponse> rows = page.items();
        return exportRows("audit_logs", "audit-logs", "audit logs", rows, ConsoleAuditLogResponse.class);
    }

    @Override
    public ExcelDownload exportSchedulerSnapshot(String tenantId) {
        ConsoleSchedulerSnapshotResponse snapshot = orchestratorPort.schedulerSnapshot(tenantId);
        List<ConsoleSchedulerSnapshotResponse.PolicySnapshot> rows = snapshot == null ? List.of() : snapshot.policies();
        return exportRows(
                "scheduler_snapshot",
                "scheduler-snapshot",
                "scheduler snapshot",
                rows,
                ConsoleSchedulerSnapshotResponse.PolicySnapshot.class);
    }

    @Override
    public ExcelDownload exportSchedulerSnapshotHistory(String tenantId, int limit) {
        List<ConsoleSchedulerSnapshotHistoryResponse> rows = orchestratorPort.schedulerSnapshotHistory(tenantId, limit);
        return exportRows(
                "scheduler_snapshot_history",
                "scheduler-snapshot-history",
                "scheduler snapshot history",
                rows,
                ConsoleSchedulerSnapshotHistoryResponse.class);
    }

    @Override
    public ExcelDownload exportWorkers(WorkerRegistryQueryRequest request) {
        PageResponse<ConsoleWorkerRegistryResponse> page = queryApplicationService.workers(request);
        List<ConsoleWorkerRegistryResponse> rows = page.items();
        return exportRows("workers", "workers", "workers", rows, ConsoleWorkerRegistryResponse.class);
    }

    @Override
    public ExcelDownload exportOutboxRetries(OutboxRetryLogQueryRequest request) {
        PageResponse<ConsoleOutboxRetryLogResponse> page = queryApplicationService.outboxRetries(request);
        List<ConsoleOutboxRetryLogResponse> rows = page.items();
        return exportRows(
                "outbox_retries", "outbox-retries", "outbox retries", rows, ConsoleOutboxRetryLogResponse.class);
    }

    @Override
    public ExcelDownload exportOutboxDeliveries(OutboxDeliveryLogQueryRequest request) {
        PageResponse<ConsoleOutboxDeliveryLogResponse> page = queryApplicationService.outboxDeliveries(request);
        List<ConsoleOutboxDeliveryLogResponse> rows = page.items();
        return exportRows(
                "outbox_deliveries",
                "outbox-deliveries",
                "outbox deliveries",
                rows,
                ConsoleOutboxDeliveryLogResponse.class);
    }

    @Override
    public ExcelDownload exportTable(
            String sheetName, String filePrefix, String title, List<Map<String, Object>> rows) {
        String fileName = filePrefix + "-" + dateTimeSupport.currentFileTimestamp() + ".xlsx";
        return new ExcelDownload(fileName, out -> writeMapWorkbookTo(out, sheetName, title, rows));
    }

    private void writeMapWorkbookTo(OutputStream out, String sheetName, String title, List<Map<String, Object>> rows) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(50)) {
            Sheet dataSheet = workbook.createSheet(sheetName);
            dataSheet.createFreezePane(0, 1, 0, 1);
            CellStyle headerStyle = createHeaderStyle(workbook);
            List<String> headers = EmptyValues.isEmpty(rows)
                    ? List.of()
                    : rows.get(0).keySet().stream().map(String::valueOf).toList();
            writeHeaders(dataSheet, headers, headerStyle);
            int rowIndex = 1;
            for (Map<String, Object> row : rows) {
                Row excelRow = dataSheet.createRow(rowIndex++);
                for (int column = 0; column < headers.size(); column++) {
                    writeCell(excelRow, column, row.get(headers.get(column)));
                }
            }
            setWidths(dataSheet, headers);
            createReadmeSheet(workbook, title);
            workbook.write(out);
        } catch (IOException exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    ResultCode.SYSTEM_ERROR.detailKey(),
                    exception,
                    "导出报表生成失败:" + exception.getMessage());
        }
    }

    private <T> ExcelDownload exportRows(
            String sheetName, String filePrefix, String title, List<T> rows, Class<T> rowType) {
        // R2-P1-9: workbook 直接写到响应流，不缓 byte[]。
        String fileName = filePrefix + "-" + dateTimeSupport.currentFileTimestamp() + ".xlsx";
        return new ExcelDownload(fileName, out -> writeWorkbookTo(out, sheetName, title, rows, rowType));
    }

    /**
     * R2-P1-9 流式 workbook 写入：SXSSF 内部 50 行窗口 + 临时磁盘 spool，整体堆压力恒定； 不再 buffer 完整 byte[] 给
     * InputStreamResource 二次拷贝。
     */
    private <T> void writeWorkbookTo(OutputStream out, String sheetName, String title, List<T> rows, Class<T> rowType) {
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(50)) {
            Sheet dataSheet = workbook.createSheet(sheetName);
            dataSheet.createFreezePane(0, 1, 0, 1);
            CellStyle headerStyle = createHeaderStyle(workbook);
            List<String> headers = extractHeaders(rowType, rows);
            writeHeaders(dataSheet, headers, headerStyle);
            int rowIndex = 1;
            for (T row : rows) {
                Row excelRow = dataSheet.createRow(rowIndex++);
                List<Object> values = extractValues(row, headers);
                for (int i = 0; i < values.size(); i++) {
                    writeCell(excelRow, i, values.get(i));
                }
            }
            setWidths(dataSheet, headers);
            createReadmeSheet(workbook, title);
            workbook.write(out);
        } catch (Exception exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    ResultCode.SYSTEM_ERROR.detailKey(),
                    exception,
                    "导出报表生成失败:" + exception.getMessage());
        }
    }

    private List<String> extractHeaders(Class<?> rowType, List<?> rows) {
        if (rowType.isRecord()) {
            RecordComponent[] components = rowType.getRecordComponents();
            List<String> headers = new ArrayList<>();
            for (RecordComponent component : components) {
                headers.add(component.getName());
            }
            return headers;
        }
        if (EmptyValues.isNotEmpty(rows) && rows.get(0) instanceof Map<?, ?> map) {
            return map.keySet().stream().map(String::valueOf).toList();
        }
        try {
            BeanInfo beanInfo = Introspector.getBeanInfo(rowType, Object.class);
            PropertyDescriptor[] propertyDescriptors = beanInfo.getPropertyDescriptors();
            return Arrays.stream(propertyDescriptors)
                    .map(PropertyDescriptor::getName)
                    .filter(name -> !"class".equals(name))
                    .sorted()
                    .collect(Collectors.toCollection(ArrayList::new));
        } catch (Exception exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    ResultCode.SYSTEM_ERROR.detailKey(),
                    exception,
                    "导出报表表头解析失败:" + exception.getMessage());
        }
    }

    private List<Object> extractValues(Object row, List<String> headers) {
        if (row instanceof Map<?, ?> map) {
            List<Object> values = new ArrayList<>();
            for (String header : headers) {
                values.add(map.get(header));
            }
            return values;
        }
        Class<?> rowType = row.getClass();
        if (rowType.isRecord()) {
            List<Object> values = new ArrayList<>();
            try {
                for (String header : headers) {
                    RecordComponent component = Arrays.stream(rowType.getRecordComponents())
                            .filter(item -> item.getName().equals(header))
                            .findFirst()
                            .orElse(null);
                    Object componentValue = component == null // empty-check: allow - Sonar S2259
                            ? null
                            : component.getAccessor().invoke(row);
                    values.add(componentValue);
                }
            } catch (Exception exception) {
                throw BizException.of(
                        ResultCode.SYSTEM_ERROR,
                        ResultCode.SYSTEM_ERROR.detailKey(),
                        exception,
                        "导出报表 record 字段读取失败:" + exception.getMessage());
            }
            return values;
        }
        List<Object> values = new ArrayList<>();
        try {
            BeanInfo beanInfo = Introspector.getBeanInfo(rowType, Object.class);
            Map<String, PropertyDescriptor> descriptors = new LinkedHashMap<>();
            for (PropertyDescriptor descriptor : beanInfo.getPropertyDescriptors()) {
                descriptors.put(descriptor.getName(), descriptor);
            }
            for (String header : headers) {
                PropertyDescriptor descriptor = descriptors.get(header);
                Object propertyValue = descriptor == null || descriptor.getReadMethod() == null
                        ? null
                        : descriptor.getReadMethod().invoke(row);
                values.add(propertyValue);
            }
        } catch (Exception exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    ResultCode.SYSTEM_ERROR.detailKey(),
                    exception,
                    "导出报表 bean 字段读取失败:" + exception.getMessage());
        }
        return values;
    }

    private void createReadmeSheet(Workbook workbook, String title) {
        Sheet sheet = workbook.createSheet(ConsoleExcelStyles.SHEET_NAME_README);
        setReadmeColumnWidth(sheet);
        CellStyle titleStyle = createReadmeTitleStyle(workbook);
        String[] lines = {
            title + " 导出报表",
            "1. 本工作簿仅供导出,不接受回传上传。",
            "2. 第一个 sheet 为报表数据。",
            "3. 列结构与当前 API 响应模型对齐。",
            "4. 导出数据可由下游消费者过滤与归档。"
        };
        for (int i = 0; i < lines.length; i++) {
            Row row = sheet.createRow(i);
            row.createCell(0).setCellValue(lines[i]);
            if (i == 0) {
                row.getCell(0).setCellStyle(titleStyle);
            }
        }
    }
}
