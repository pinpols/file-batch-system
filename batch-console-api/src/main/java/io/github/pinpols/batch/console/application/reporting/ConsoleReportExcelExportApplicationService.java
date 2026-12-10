package io.github.pinpols.batch.console.application.reporting;

import io.github.pinpols.batch.console.application.contract.query.ConsoleReportExportQueryRequest;
import io.github.pinpols.batch.console.application.contract.response.ExcelDownload;

/** 报表导出用例入口：在应用层聚合各上下文的只读查询并输出 Excel。 */
public interface ConsoleReportExcelExportApplicationService {

    ExcelDownload exportJobInstances(ConsoleReportExportQueryRequest request);

    ExcelDownload exportWorkflowRuns(ConsoleReportExportQueryRequest request);

    ExcelDownload exportOperationAudits(ConsoleReportExportQueryRequest request);

    ExcelDownload exportAlertEvents(ConsoleReportExportQueryRequest request);
}
