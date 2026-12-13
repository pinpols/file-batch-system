package io.github.pinpols.batch.console.infrastructure.excel;

import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.*;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.createOptionalMarkStyle;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.createRequiredMarkStyle;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.setWidths;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.writeHeaders;
import static io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles.writeTemplateHeaders;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.infrastructure.config.DefaultTenantConfigPackageExcelService;
import io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.PackageValidationResult;
import io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.SheetResult;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelPreviewWorkbookSupport;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelPreviewWorkbookSupport.WorkbookIssue;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelStyles;
import io.github.pinpols.batch.console.support.excel.TenantConfigPackageExcelImportStore.PackageExcelSession;

/**
 * 为租户配置包生成 Excel 工作簿(导出、模板、预览)。从 {@link DefaultTenantConfigPackageExcelService} 抽出以缩减类体积。
 */
public class ConfigPackageExcelWorkbookWriter {

    private static final String EMPTY = "";
    private static final String GUIDE_LEVEL_REQUIRED = "必填";
    private static final String GUIDE_LEVEL_COMMON = "常用";
    private static final String GUIDE_LEVEL_ADVANCED = "高级";
    private static final String GUIDE_LEVEL_OPTIONAL = "可选";

    private static final Set<String> FILE_TEMPLATE_COMMON_OPTIONAL_COLUMNS = Set.of(
            COL_TENANT_ID,
            ConfigPackageExcelSchema.COL_BIZ_TYPE,
            ConfigPackageExcelSchema.FileTemplate.COL_CHARSET,
            ConfigPackageExcelSchema.FileTemplate.COL_LINE_SEPARATOR,
            ConfigPackageExcelSchema.FileTemplate.COL_DELIMITER,
            ConfigPackageExcelSchema.FileTemplate.COL_QUOTE_CHAR,
            ConfigPackageExcelSchema.FileTemplate.COL_ESCAPE_CHAR,
            ConfigPackageExcelSchema.FileTemplate.COL_HEADER_ROWS,
            ConfigPackageExcelSchema.FileTemplate.COL_FOOTER_ROWS,
            ConfigPackageExcelSchema.FileTemplate.COL_FIELD_MAPPINGS,
            ConfigPackageExcelSchema.FileTemplate.COL_VALIDATION_RULE_SET,
            ConfigPackageExcelSchema.FileTemplate.COL_QUERY_PARAM_SCHEMA,
            ConfigPackageExcelSchema.FileTemplate.COL_STREAMING_ENABLED,
            ConfigPackageExcelSchema.FileTemplate.COL_PAGE_SIZE,
            ConfigPackageExcelSchema.FileTemplate.COL_FETCH_SIZE,
            ConfigPackageExcelSchema.FileTemplate.COL_CHUNK_SIZE,
            ConfigPackageExcelSchema.COL_ENABLED,
            ConfigPackageExcelSchema.COL_VERSION,
            ConfigPackageExcelSchema.COL_DESCRIPTION);

    /** 兼容转发：dropdown 数组权威源已移到 {@link ConfigPackageSheetSpecs}，测试仍引用 writer 入口。 */
    static final String[] JOB_TYPE_DROPDOWN = ConfigPackageSheetSpecs.JOB_TYPE_DROPDOWN;

    static final String[] SCHEDULE_TYPE_DROPDOWN = ConfigPackageSheetSpecs.SCHEDULE_TYPE_DROPDOWN;

    static final String[] PIPELINE_TYPE_DROPDOWN = ConfigPackageSheetSpecs.PIPELINE_TYPE_DROPDOWN;

    static final String[] STAGE_CODE_DROPDOWN = ConfigPackageSheetSpecs.STAGE_CODE_DROPDOWN;

    public static final List<String> RESOURCE_QUEUE_COLUMNS = ConfigPackageExcelSchema.ResourceQueue.COLUMNS;

    public static final List<String> BUSINESS_CALENDAR_COLUMNS = ConfigPackageExcelSchema.BusinessCalendar.COLUMNS;

    public static final List<String> BATCH_WINDOW_COLUMNS = ConfigPackageExcelSchema.BatchWindow.COLUMNS;

    public static final List<String> JOB_COLUMNS = ConfigPackageExcelSchema.JobDefinition.COLUMNS;

    public static final List<String> JOB_MONITORING_POLICY_COLUMNS =
            List.copyOf(ConfigPackageExcelSchema.JobMonitoringPolicy.COLUMNS);

    public static final List<String> WORKFLOW_MONITORING_POLICY_COLUMNS =
            List.copyOf(ConfigPackageExcelSchema.WorkflowMonitoringPolicy.COLUMNS);

    public static final List<String> CHANNEL_COLUMNS = ConfigPackageExcelSchema.FileChannel.COLUMNS;

    public static final List<String> FILE_TEMPLATE_COLUMNS = ConfigPackageExcelSchema.FileTemplate.COLUMNS;

    public static final List<String> WF_DEF_COLUMNS = ConfigPackageExcelSchema.WorkflowDefinition.COLUMNS;

    public static final List<String> WF_NODE_COLUMNS = ConfigPackageExcelSchema.WorkflowNode.COLUMNS;

    public static final List<String> WF_EDGE_COLUMNS = ConfigPackageExcelSchema.WorkflowEdge.COLUMNS;

    private final List<ConfigPackageSheetSpecs.SheetDef> sheetDefs;
    private final List<ConfigPackageSheetSpecs.SheetDef> exportSheetDefs;
    private final List<ConfigPackageSheetSpecs.SheetDef> allSheetDefs;
    private final boolean mixedFileDirections;
    private final MessageSource messageSource;
    private final ConfigPackageWorkbookSupplementWriter supplementWriter;
    private final ConfigPackageSheetSpecs sheetSpecs;

    public ConfigPackageExcelWorkbookWriter(MessageSource messageSource) {
        this(messageSource, List.of("ALL"));
    }

    public ConfigPackageExcelWorkbookWriter(MessageSource messageSource, List<String> scenarios) {
        this.messageSource = messageSource;
        this.supplementWriter = new ConfigPackageWorkbookSupplementWriter(messageSource);
        this.sheetSpecs = new ConfigPackageSheetSpecs(messageSource);
        this.allSheetDefs = sheetSpecs.build();
        this.sheetDefs = sheetSpecs.project(scenarios);
        Set<String> normalized = ConfigPackageSampleDataFactory.normalizeScenarios(scenarios);
        this.mixedFileDirections = normalized.contains("ALL")
                || normalized.contains("WORKFLOW")
                || (normalized.stream().anyMatch(value -> value.startsWith("IMPORT"))
                        && normalized.stream().anyMatch(value -> value.startsWith("EXPORT")));
        // 若列表列有值，则优先使用该列而不是标量投影。
        // 保留已退役工作表定义，仅用于识别并拒绝包含这些工作表的上传。
        this.exportSheetDefs = sheetDefs.stream()
                .filter(def -> !PIPELINE_SHEET.equals(def.name()) && !STEP_SHEET.equals(def.name()))
                .toList();
    }

    /**
     * R2-P1-9 兼容入口：保留 byte[] 签名给老调用方；底层走 streaming 路径，但仍在内存里 buffer 一次。 新代码请改用 {@link
     * #writeExportWorkbook(OutputStream, List)} 避免 double-copy。
     */
    public byte[] buildExportWorkbook(List<List<Map<String, Object>>> sheetDataList) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeExportWorkbook(out, sheetDataList);
            return out.toByteArray();
        } catch (IOException e) {
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.excel.export_workbook_failed");
        }
    }

    /**
     * R2-P1-9 流式导出：直接把 SXSSF workbook 写到调用方的 {@link OutputStream}（通常是 HTTP response）， 不在堆里缓
     * byte[]。SXSSF 自己用 50 行窗口 + 临时磁盘 spool，内存压力恒定。
     */
    public void writeExportWorkbook(OutputStream out, List<List<Map<String, Object>>> sheetDataList)
            throws IOException {
        Locale locale = LocaleContextHolder.getLocale();
        try (SXSSFWorkbook wb = new SXSSFWorkbook(50)) {
            for (ConfigPackageSheetSpecs.SheetDef def : exportSheetDefs) {
                int sourceIndex = sheetIndex(def.name());
                writeDataSheet(wb, def, sheetDataList.get(sourceIndex), locale);
            }
            supplementWriter.createFocusedReadmeSheet(wb, locale, exportSheetDefs);
            supplementWriter.createFillOrderSheet(wb, exportSheetDefs);
            supplementWriter.createDependencyGuideSheet(wb);
            supplementWriter.createFiveWorkerExampleSheet(wb);
            supplementWriter.createBundleExampleSheet(wb);
            supplementWriter.createDictionarySheet(wb, locale);
            createFieldGuideSheet(wb);
            ConsoleExcelStyles.createValidationSheet(wb);
            wb.write(out);
        }
    }

    private int sheetIndex(String sheetName) {
        for (int i = 0; i < allSheetDefs.size(); i++) {
            if (allSheetDefs.get(i).name().equals(sheetName)) {
                return i;
            }
        }
        throw new IllegalArgumentException("unknown configuration sheet: " + sheetName);
    }

    /** R2-P1-9 兼容入口：底层走 streaming。新代码请改用 {@link #writeTemplateWorkbook(OutputStream)}。 */
    public byte[] buildTemplateWorkbook() {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writeTemplateWorkbook(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.excel.template_workbook_failed");
        }
    }

    /** R2-P1-9 流式模板导出，直接把 workbook 写到调用方 stream。 */
    public void writeTemplateWorkbook(OutputStream out) throws IOException {
        Locale locale = LocaleContextHolder.getLocale();
        try (SXSSFWorkbook wb = new SXSSFWorkbook(50)) {
            for (ConfigPackageSheetSpecs.SheetDef def : exportSheetDefs) {
                writeDataSheet(wb, def, List.of(), locale);
            }
            supplementWriter.createFocusedReadmeSheet(wb, locale, exportSheetDefs);
            supplementWriter.createFillOrderSheet(wb, exportSheetDefs);
            supplementWriter.createDependencyGuideSheet(wb);
            supplementWriter.createFiveWorkerExampleSheet(wb);
            supplementWriter.createBundleExampleSheet(wb);
            supplementWriter.createDictionarySheet(wb, locale);
            createFieldGuideSheet(wb);
            ConsoleExcelStyles.createValidationSheet(wb);
            wb.write(out);
        }
    }

    /** 生成仅包含当前场景工作表的模板。 */
    public void writeFocusedTemplateWorkbook(OutputStream out) throws IOException {
        Locale locale = LocaleContextHolder.getLocale();
        try (SXSSFWorkbook wb = new SXSSFWorkbook(50)) {
            for (ConfigPackageSheetSpecs.SheetDef def : exportSheetDefs) {
                writeDataSheet(wb, def, List.of(), locale);
            }
            supplementWriter.createFocusedReadmeSheet(wb, locale, exportSheetDefs);
            supplementWriter.createFillOrderSheet(wb, exportSheetDefs);
            supplementWriter.createDictionarySheet(wb, locale);
            createFieldGuideSheet(wb);
            ConsoleExcelStyles.createValidationSheet(wb);
            wb.write(out);
        }
    }

    /** R2-P1-9 兼容入口：底层走 streaming。新代码请改用 {@link #writePreviewWorkbook}。 */
    public byte[] buildPreviewWorkbook(PackageExcelSession session, PackageValidationResult result) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            writePreviewWorkbook(out, session, result);
            return out.toByteArray();
        } catch (IOException e) {
            throw BizException.of(ResultCode.SYSTEM_ERROR, "error.excel.preview_failed");
        }
    }

    /**
     * R2-P1-9 流式预览导出。XSSFWorkbook 内部仍 buffer（预览需 cell comment，不能用 SXSSF）， 但消除外层 byte[] 拷贝；workbook 直接
     * write 到响应流。
     */
    public void writePreviewWorkbook(OutputStream out, PackageExcelSession session, PackageValidationResult result)
            throws IOException {
        Locale locale = LocaleContextHolder.getLocale();
        List<List<Map<String, String>>> sessionData = List.of(
                session.resourceQueueRows(),
                session.businessCalendarRows(),
                session.batchWindowRows(),
                session.jobRows(),
                session.jobMonitoringPolicyRows(),
                session.fileChannelRows(),
                session.fileTemplateRows(),
                session.workflowDefinitionRows(),
                session.workflowNodeRows(),
                session.workflowEdgeRows(),
                session.workflowMonitoringPolicyRows());
        List<SheetResult> results = List.of(
                result.resourceQueues(),
                result.businessCalendars(),
                result.batchWindows(),
                result.jobs(),
                result.jobMonitoringPolicies(),
                result.channels(),
                result.fileTemplates(),
                result.wfDefs(),
                result.wfNodes(),
                result.wfEdges(),
                result.workflowMonitoringPolicies());
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            for (ConfigPackageSheetSpecs.SheetDef def : exportSheetDefs) {
                int sourceIndex = sheetIndex(def.name());
                writePreviewSheet(
                        wb,
                        def,
                        sessionData.get(sourceIndex),
                        results.get(sourceIndex).issues(),
                        locale);
            }
            ConsoleExcelPreviewWorkbookSupport.populateValidationSheet(wb, result.allIssues());
            wb.write(out);
        }
    }

    private static Sheet createDataSheet(Workbook wb, String name) {
        Sheet sheet = wb.createSheet(name);
        int color =
                switch (name) {
                    case RESOURCE_QUEUE_SHEET, BUSINESS_CALENDAR_SHEET, BATCH_WINDOW_SHEET ->
                        ConsoleExcelStyles.TAB_COLOR_RESOURCE;
                    case JOB_MONITORING_POLICY_SHEET, WORKFLOW_MONITORING_POLICY_SHEET ->
                        ConsoleExcelStyles.TAB_COLOR_POLICY;
                    default -> ConsoleExcelStyles.TAB_COLOR_CORE;
                };
        ConsoleExcelStyles.applySheetTabColor(sheet, color);
        sheet.createFreezePane(0, 1, 0, 1);
        return sheet;
    }

    private void writeDataSheet(
            Workbook wb, ConfigPackageSheetSpecs.SheetDef def, List<Map<String, Object>> dataRows, Locale locale) {
        Sheet sheet = createDataSheet(wb, def.name());
        writeTemplateHeaders(sheet, def.columns(), def.guides(), wb, messageSource, locale);
        CellStyle textStyle = ConsoleExcelStyles.applyTextDataStyleToColumns(
                wb, sheet, def.columns().size());
        CellStyle alternateStyle = ConsoleExcelStyles.createZebraTextDataStyle(wb);
        int idx = 1;
        for (Map<String, Object> row : dataRows) {
            Row dataRow = sheet.createRow(idx++);
            for (int c = 0; c < def.columns().size(); c++) {
                Object val = row.get(def.columns().get(c));
                Cell cell = dataRow.createCell(c);
                cell.setCellStyle(dataRow.getRowNum() % 2 == 0 ? alternateStyle : textStyle);
                String cellText;
                if (val == null) {
                    cellText = EMPTY;
                } else {
                    String serializedCellText = String.valueOf(val);
                    cellText = ConsoleExcelStyles.escapeFormula(serializedCellText);
                }
                cell.setCellValue(cellText);
            }
        }
        int lastDataRow = Math.max(0, idx - 1);
        sheet.setAutoFilter(
                new CellRangeAddress(0, lastDataRow, 0, def.columns().size() - 1));
        applyValidations(def, sheet, locale);
        applyRequiredColumnValidations(def, sheet);
        setWidths(sheet, def.columns());
    }

    private void writePreviewSheet(
            Workbook wb,
            ConfigPackageSheetSpecs.SheetDef def,
            List<Map<String, String>> dataRows,
            List<WorkbookIssue> sheetIssues,
            Locale locale) {
        Sheet sheet = createDataSheet(wb, def.name());
        CellStyle headerStyle = ConsoleExcelStyles.createHeaderStyle(wb);
        writeHeaders(sheet, def.columns(), headerStyle);
        CellStyle textStyle = ConsoleExcelStyles.applyTextDataStyleToColumns(
                wb, sheet, def.columns().size());
        int idx = 1;
        for (Map<String, String> row : dataRows) {
            Row dataRow = sheet.createRow(idx++);
            for (int c = 0; c < def.columns().size(); c++) {
                String val = row.get(def.columns().get(c));
                Cell cell = dataRow.createCell(c);
                cell.setCellStyle(textStyle);
                cell.setCellValue(val == null ? EMPTY : val);
            }
        }
        int lastDataRow = Math.max(0, idx - 1);
        sheet.setAutoFilter(
                new CellRangeAddress(0, lastDataRow, 0, def.columns().size() - 1));
        applyValidations(def, sheet, locale);
        applyRequiredColumnValidations(def, sheet);
        ConsoleExcelPreviewWorkbookSupport.addIssueComments(sheet, def.columns(), sheetIssues, 0);
        setWidths(sheet, def.columns());
    }

    private static void applyRequiredColumnValidations(ConfigPackageSheetSpecs.SheetDef def, Sheet sheet) {
        DataValidationHelper helper = sheet.getDataValidationHelper();
        for (int c = 0; c < def.columns().size(); c++) {
            String columnName = def.columns().get(c);
            ConsoleExcelStyles.ColumnGuide guide = def.guides().get(columnName);
            boolean requiredFieldGuideIsNotApplicable =
                    guide == null || !guide.required() || EmptyValues.isNotEmpty(guide.allowedValues());
            if (requiredFieldGuideIsNotApplicable) {
                continue;
            }
            String excelColumn = CellReference.convertNumToColString(c);
            DataValidationConstraint constraint = helper.createCustomConstraint("LEN(TRIM(" + excelColumn + "2))>0");
            CellRangeAddressList range = new CellRangeAddressList(1, ConsoleExcelStyles.DEFAULT_DROPDOWN_MAX_ROW, c, c);
            DataValidation validation = helper.createValidation(constraint, range);
            validation.setEmptyCellAllowed(false);
            validation.setShowErrorBox(true);
            validation.createErrorBox("必填字段", columnName + " 是必填列，请填写后再继续。");
            validation.createPromptBox("必填字段", "请填写 " + columnName + "。");
            validation.setShowPromptBox(true);
            sheet.addValidationData(validation);
        }
    }

    private void applyValidations(ConfigPackageSheetSpecs.SheetDef def, Sheet sheet, Locale locale) {
        def.validationApplier().accept(sheet, locale);
    }

    private void createFieldGuideSheet(Workbook wb) {
        Sheet sheet = wb.createSheet(ConsoleExcelStyles.SHEET_NAME_GUIDE);
        ConsoleExcelStyles.applySheetTabColor(sheet, ConsoleExcelStyles.TAB_COLOR_GUIDE);
        setGuideColumnWidths(sheet);
        GuideStyles styles = buildGuideStyles(wb);
        writeGuideHeader(sheet, styles.head());
        int rowIdx = 1;
        // 记录每个 sheet 的起止行号，最后做第一列合并（per-sheet 一段，垂直居中），更美观、可读
        for (ConfigPackageSheetSpecs.SheetDef spec : exportSheetDefs) {
            int sectionStart = rowIdx;
            for (int ci = 0; ci < spec.columns().size(); ci++) {
                String colName = spec.columns().get(ci);
                Row row = sheet.createRow(rowIdx++);
                row.setHeightInPoints(18);
                ConsoleExcelStyles.ColumnGuide guide = spec.guides().get(colName);
                GuideRowData rowData = new GuideRowData(
                        spec.name(),
                        ci == 0 ? spec.name() : EMPTY,
                        colName,
                        guide,
                        appliesToFor(spec.name(), colName),
                        fillExampleFor(spec.name(), colName, guide));
                writeGuideRow(row, rowData, styles, ci);
                if ("query_param_schema".equals(colName) && mixedFileDirections) {
                    Row exportRow = sheet.createRow(rowIdx++);
                    GuideRowData export = new GuideRowData(
                            spec.name(),
                            EMPTY,
                            colName,
                            guide,
                            "EXPORT",
                            ConfigPackageSheetSpecs.EXAMPLE_EXPORT_QUERY_PARAM_SCHEMA);
                    writeGuideRow(exportRow, export, styles, ci);
                    writeGuideCell(exportRow, 7, export.fillExample(), styles.body());
                    writeGuideCell(row, 8, "IMPORT", styles.body());
                }
            }
            int sectionEnd = rowIdx - 1;
            // 单 sheet 多列时合并第一列；单列 sheet 无需合并
            if (sectionEnd > sectionStart) {
                sheet.addMergedRegion(new CellRangeAddress(sectionStart, sectionEnd, 0, 0));
            }
        }
    }

    private static void setGuideColumnWidths(Sheet sheet) {
        sheet.setColumnWidth(0, 6500); // 所属 Sheet
        sheet.setColumnWidth(1, 7000); // 列名
        sheet.setColumnWidth(2, 3500); // 必填
        sheet.setColumnWidth(3, 3500); // 填写层级
        sheet.setColumnWidth(4, 3500); // 类型
        sheet.setColumnWidth(5, 14000); // 可选值
        sheet.setColumnWidth(6, 18000); // 说明
        sheet.setColumnWidth(7, 7000); // 示例
        sheet.setColumnWidth(8, 8000); // 适用 Worker
        sheet.setColumnWidth(9, 9000); // 默认值 / 留空行为
        sheet.setColumnWidth(10, 20000); // 填写示例（完整可抄片段）
    }

    private GuideStyles buildGuideStyles(Workbook wb) {
        CellStyle bodyStyle = ConsoleExcelStyles.createDataStyle(wb);
        bodyStyle.setWrapText(true);
        CellStyle requiredStyle = createRequiredMarkStyle(wb);
        requiredStyle.setWrapText(true);
        CellStyle optionalStyle = createOptionalMarkStyle(wb);
        optionalStyle.setWrapText(true);
        return new GuideStyles(ConsoleExcelStyles.createHeaderStyle(wb), bodyStyle, requiredStyle, optionalStyle);
    }

    private static void writeGuideHeader(Sheet sheet, CellStyle headStyle) {
        Row header = sheet.createRow(0);
        header.setHeightInPoints(22);
        String[] headers = {"所属 Sheet", "列名", "必填", "填写层级", "类型", "可选值", "说明", "示例", "适用 Worker", "默认值/留空行为", "填写示例"};
        for (int i = 0; i < headers.length; i++) {
            Cell c = header.createCell(i);
            c.setCellValue(headers[i]);
            c.setCellStyle(headStyle);
        }
    }

    private void writeGuideRow(Row row, GuideRowData rowData, GuideStyles styles, int columnIndex) {
        ConsoleExcelStyles.ColumnGuide guide = rowData.guide();
        boolean isRequired = guide != null && guide.required();
        writeGuideCell(row, 0, rowData.sectionLabel(), styles.body());
        if (EmptyValues.isNotBlank(rowData.sectionLabel())) {
            addSheetLink(row.getCell(0), rowData.sheetName(), 0);
        }
        writeGuideCell(row, 1, rowData.columnName(), styles.body());
        addSheetLink(row.getCell(1), rowData.sheetName(), columnIndex);
        boolean cronExpression =
                JOB_SHEET.equals(rowData.sheetName()) && COL_SCHEDULE_EXPR.equals(rowData.columnName());
        String requirement = cronExpression ? "CRON 时必填" : (isRequired ? "★ 必填" : "选填");
        writeGuideCell(row, 2, requirement, isRequired ? styles.required() : styles.optional());
        writeGuideCell(row, 3, guideLevelFor(rowData.sheetName(), rowData.columnName(), isRequired), styles.body());
        writeGuideCell(row, 4, guideOrEmpty(guide, ConsoleExcelStyles.ColumnGuide::formatHint), styles.body());
        writeGuideCell(row, 5, guide == null ? EMPTY : joinAllowedValues(guide), styles.body());
        writeGuideCell(row, 6, guideOrEmpty(guide, ConsoleExcelStyles.ColumnGuide::description), styles.body());
        writeGuideCell(row, 7, guideOrEmpty(guide, ConsoleExcelStyles.ColumnGuide::example), styles.body());
        writeGuideCell(row, 8, rowData.appliesTo() == null ? EMPTY : rowData.appliesTo(), styles.body());
        writeGuideCell(
                row,
                9,
                guide == null // empty-check: allow - Sonar S2259
                        ? EMPTY
                        : cronExpression ? "CRON 时不可留空；MANUAL 时可留空。" : defaultBehaviorFor(rowData.columnName(), guide),
                styles.body());
        writeGuideCell(row, 10, rowData.fillExample() == null ? EMPTY : rowData.fillExample(), styles.body());
    }

    private record GuideRowData(
            String sheetName,
            String sectionLabel,
            String columnName,
            ConsoleExcelStyles.ColumnGuide guide,
            String appliesTo,
            String fillExample) {}

    public static String guideLevelFor(String sheetName, String colName, boolean required) {
        if (required) {
            return GUIDE_LEVEL_REQUIRED;
        }
        if (!FILE_TEMPLATE_SHEET.equals(sheetName)) {
            return GUIDE_LEVEL_OPTIONAL;
        }
        return FILE_TEMPLATE_COMMON_OPTIONAL_COLUMNS.contains(colName) ? GUIDE_LEVEL_COMMON : GUIDE_LEVEL_ADVANCED;
    }

    /**
     * 「填写示例」列：完整可直接复制改写的片段，区别于第 7 列短「示例」。 对最难填的 JSON/SQL 字段给真实非空结构（提取自 e2e fixture），import vs export
     * 两套结构都覆盖；其他字段回退到短示例。
     */
    public static String fillExampleFor(String sheetName, String colName, ConsoleExcelStyles.ColumnGuide guide) {
        String override = ConfigPackageSheetSpecs.FILL_EXAMPLE_OVERRIDE
                .getOrDefault(sheetName, Map.of())
                .get(colName);
        if (override != null) {
            return override;
        }
        return guideOrEmpty(guide, ConsoleExcelStyles.ColumnGuide::example);
    }

    public static String guideOrEmpty(
            ConsoleExcelStyles.ColumnGuide guide, Function<ConsoleExcelStyles.ColumnGuide, String> getter) {
        return guide == null ? EMPTY : getter.apply(guide);
    }

    /**
     * 字段说明 sheet「适用 Worker」列。先查 per-column 覆盖（少数 worker-specific 字段），未命中走 per-sheet 默认。
     *
     * <p>Worker 缩写：I=IMPORT / E=EXPORT / P=PROCESS / D=DISPATCH / A=ATOMIC / G=GENERAL / W=WORKFLOW；ALL = 全部。
     */
    public static String appliesToFor(String sheetName, String colName) {
        String override = APPLIES_TO_OVERRIDE.getOrDefault(sheetName, Map.of()).get(colName);
        if (override != null) return override;
        return APPLIES_TO_SHEET_DEFAULT.getOrDefault(sheetName, "ALL");
    }

    /** Per-sheet 默认「适用 Worker」（覆盖大多数列）。 */
    private static final Map<String, String> APPLIES_TO_SHEET_DEFAULT = Map.ofEntries(
            Map.entry(RESOURCE_QUEUE_SHEET, "ALL（任意 Job 引用时必填）"),
            Map.entry(BUSINESS_CALENDAR_SHEET, "ALL（任意 Job 引用时必填）"),
            Map.entry(BATCH_WINDOW_SHEET, "ALL（任意 Job/Node 引用时必填）"),
            Map.entry(JOB_SHEET, "ALL（5 类 Worker + GENERAL / WORKFLOW 共用）"),
            Map.entry(CHANNEL_SHEET, "DISPATCH 主；IMPORT.RECEIVE 次"),
            Map.entry(FILE_TEMPLATE_SHEET, "IMPORT / EXPORT（DISPATCH 引用上游产物时间接用）"),
            Map.entry(PIPELINE_SHEET, "IMPORT / EXPORT / PROCESS / DISPATCH（按 pipeline_type）"),
            Map.entry(STEP_SHEET, "IMPORT / EXPORT / PROCESS / DISPATCH（按 pipeline_type 收窄 stage_code）"),
            Map.entry(WF_DEF_SHEET, "WORKFLOW（编排层，可组合其他 4 类 Job）"),
            Map.entry(WF_NODE_SHEET, "WORKFLOW"),
            Map.entry(WF_EDGE_SHEET, "WORKFLOW"));

    /**
     * Per-column 覆盖（少数 worker-specific 字段，比 sheet 默认更精确）。
     *
     * <p>没有列在这里的字段一律走 {@link #APPLIES_TO_SHEET_DEFAULT}。
     */
    private static final Map<String, Map<String, String>> APPLIES_TO_OVERRIDE = Map.ofEntries(
            Map.entry(
                    JOB_SHEET,
                    Map.of(
                            COL_JOB_TYPE,
                            "决定本作业 Worker：GENERAL/IMPORT/EXPORT/PROCESS/DISPATCH/ATOMIC/WORKFLOW",
                            COL_EXECUTION_HANDLER,
                            "GENERAL（普通任务）执行 bean 名；其他 worker 不用",
                            COL_DEFAULT_PARAMS,
                            "IMPORT/EXPORT：用 templateCode 引用 file_template_config")),
            Map.entry(
                    PIPELINE_SHEET,
                    Map.of(COL_PIPELINE_TYPE, "决定 Worker 类型和 stage 候选集（IMPORT/EXPORT/PROCESS/DISPATCH）")),
            Map.entry(STEP_SHEET, Map.of(COL_STAGE_CODE, "按 pipeline_type 收窄；填非法 stage preview 报错")),
            Map.entry(
                    FILE_TEMPLATE_SHEET,
                    Map.of(
                            "default_query_sql", "EXPORT only（单条 SELECT）",
                            "query_param_schema", "IMPORT 用 jdbcMappedImport / EXPORT 用 jdbcMappedExport",
                            "field_mappings", "IMPORT / EXPORT 用（结构不同，见填写示例）",
                            "naming_rule", "EXPORT 用",
                            "header_template", "EXPORT 用",
                            "trailer_template", "EXPORT 用")),
            Map.entry(CHANNEL_SHEET, Map.of("config_json", "DISPATCH 用（endpoint + 凭据）；IMPORT.RECEIVE 用源凭据")),
            Map.entry(
                    WF_NODE_SHEET,
                    Map.of(
                            "node_type", "新 WORKFLOW 节点：START/END/JOB/GATEWAY/WAIT；TASK 为历史类型",
                            "related_job_code", "WORKFLOW 节点引用的其他 Job（任意 worker 类型）")));

    public static String joinAllowedValues(ConsoleExcelStyles.ColumnGuide guide) {
        if (guide == null || EmptyValues.isEmpty(guide.allowedValues())) {
            return EMPTY;
        }
        return String.join(" / ", guide.allowedValues());
    }

    public static String defaultBehaviorFor(String colName, ConsoleExcelStyles.ColumnGuide guide) {
        if (guide == null) {
            return EMPTY;
        }
        if (guide.required()) {
            return "必须填写；留空会在预览阶段报错。";
        }
        if (guide.readOnly()) {
            return "系统导出字段；导入模板通常不用填写。";
        }
        if (COL_TENANT_ID.equals(colName)) {
            return "可留空；系统使用当前登录/选择租户。";
        }
        if (COL_ENABLED.equals(colName)) {
            return "可留空；通常按启用处理，需禁用时填 FALSE。";
        }
        if (COL_VERSION.equals(colName)) {
            return "可留空；通常按版本 1 处理。";
        }
        if (COL_DESCRIPTION.equals(colName)) {
            return "可留空；仅作为备注。";
        }
        if (guide.description() != null && guide.description().contains("留空默认")) {
            return "可留空；按说明中的默认值处理。";
        }
        if (EmptyValues.isBlank(guide.example())) {
            return "可留空；不覆盖现有可选配置。";
        }
        String example = guide.example().trim();
        if (example.indexOf('\n') >= 0 || example.indexOf('\r') >= 0 || example.length() > 60) {
            return "可留空；需要时参考右侧「填写示例」列。";
        }
        String suffix = example.endsWith("。") ? EMPTY : "。";
        return "可留空；建议值/常用值：" + example + suffix;
    }

    private record GuideStyles(CellStyle head, CellStyle body, CellStyle required, CellStyle optional) {}

    private void writeGuideCell(Row row, int col, String value, CellStyle style) {
        Cell cell = row.createCell(col);
        cell.setCellValue(value);
        cell.setCellStyle(style);
    }

    private static void addSheetLink(Cell cell, String targetSheetName, int columnIndex) {
        CreationHelper creationHelper = cell.getSheet().getWorkbook().getCreationHelper();
        Hyperlink link = creationHelper.createHyperlink(HyperlinkType.DOCUMENT);
        link.setAddress("'" + targetSheetName.replace("'", "''") + "'!"
                + CellReference.convertNumToColString(columnIndex) + "1");
        cell.setHyperlink(link);
    }
}
