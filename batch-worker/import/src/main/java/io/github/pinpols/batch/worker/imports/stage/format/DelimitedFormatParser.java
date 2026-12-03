package io.github.pinpols.batch.worker.imports.stage.format;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.univocity.parsers.csv.CsvParser;
import com.univocity.parsers.csv.CsvParserSettings;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.imports.domain.ImportJobContext;
import io.github.pinpols.batch.worker.imports.domain.ImportPayload;

/**
 * 将分隔文本（CSV、TSV、管道符分隔等）解析为 NDJSON 记录。
 *
 * <p>Backed by Univocity Parsers (RFC 4180 严格解析：正确处理嵌入引号、跨行字段、转义、 BOM、CR/LF 混合换行符)。替换了原手写
 * tokenizer，免费获得边界 case 覆盖。
 */
public class DelimitedFormatParser implements FormatParser {

    /** 解析器允许的最大列数；字段长度不设限，整体大小由预处理落盘阈值约束。 */
    private static final int MAX_COLUMNS = 10_000;

    private static final String KEY_SCHEMA_FIELDS = PipelineRuntimeKeys.IMPORT_SCHEMA_FIELDS;
    private static final String ERROR_CODE_LINE_INVALID = "IMPORT_PARSE_LINE_INVALID";

    private final ParseSupport support;

    public DelimitedFormatParser(ParseSupport support) {
        this.support = support;
    }

    // CPD-OFF: 分隔文本解析器和定长文本解析器有意共用格式解析器生命周期。
    @Override
    public long parse(ImportJobContext context, FormatParseRequest request, BufferedWriter writer) throws Exception {
        boolean preserveLogicalRow = request.preserveLogicalRow();
        if (!request.hasText()) {
            return 0L;
        }
        ImportPayload importPayload = request.importPayload();
        Object templateConfig = request.templateConfig();
        int footerRows = support.resolveInt(
                importPayload == null ? null : importPayload.footerRows(), templateConfig, "footer_rows", 0);
        int headerRows = support.resolveInt(
                importPayload == null ? null : importPayload.headerRows(), templateConfig, "header_rows", 0);
        boolean withHeader = importPayload != null && importPayload.withHeader() != null
                ? importPayload.withHeader()
                : headerRows > 0;
        String delimiter = resolveDelimiter(importPayload, templateConfig);

        CsvParserSettings parserSettings = buildSettings(delimiter);
        CsvParser parser = new CsvParser(parserSettings);
        // 无表头时按位置绑定:列名取模板 field_mappings 的 name 顺序(模板缺省才回退硬编码示例 schema);
        // 有表头时此初值会被文件首行覆盖(见下方 withHeader 分支)。
        List<String> headers = support.positionalHeaders(templateConfig);
        DelimitedParseOptions options =
                new DelimitedParseOptions(templateConfig, footerRows, headerRows, withHeader, preserveLogicalRow);
        List<String[]> footerBuffer = footerRows > 0 ? new ArrayList<>(footerRows + 1) : null;
        try (BufferedReader reader = request.openTextReader()) {
            parser.beginParsing(reader);
            return parseRows(context, writer, parser, options, headers, footerBuffer);
        } finally {
            parser.stopParsing();
        }
    }

    private long parseRows(
            ImportJobContext context,
            BufferedWriter writer,
            CsvParser parser,
            DelimitedParseOptions options,
            List<String> headers,
            List<String[]> footerBuffer) {
        long recordNo = 0L;

        String[] row;
        int nonBlankLineNo = 0;
        while ((row = parser.parseNext()) != null) {
            nonBlankLineNo++;
            boolean lineBelongsToHeader = (options.withHeader() || options.headerRows() > 0)
                    && nonBlankLineNo <= Math.max(options.headerRows(), 1);
            if (lineBelongsToHeader) {
                if (nonBlankLineNo == 1) {
                    headers = toHeaders(row);
                    // 与 Excel 对齐:配了 field_mappings 时,required 列必须在文件表头里找到——
                    // 缺列即 PARSE 期 fail-fast 报"缺哪列",而非静默整列 null 让 VALIDATE 误报"字段缺失"。
                    validateRequiredHeaders(headers, options.templateConfig());
                    context.getAttributes().put(KEY_SCHEMA_FIELDS, new ArrayList<>(headers));
                }
                continue;
            }
            if (options.footerRows() > 0) {
                footerBuffer.add(row);
                if (footerBuffer.size() <= options.footerRows()) {
                    continue;
                }
                row = footerBuffer.remove(0);
            }
            recordNo++;
            parseRecord(context, writer, options.preserveLogicalRow(), headers, recordNo, row);
        }
        return recordNo;
    }

    private void parseRecord(
            ImportJobContext context,
            BufferedWriter writer,
            boolean preserveLogicalRow,
            List<String> headers,
            long recordNo,
            String[] row) {
        try {
            if (row.length == 0 || isAllBlank(row)) {
                support.recordParseError(context, recordNo, ERROR_CODE_LINE_INVALID, "empty line", "");
                return;
            }
            Map<String, String> rowMap = new LinkedHashMap<>();
            for (int i = 0; i < headers.size(); i++) {
                rowMap.put(headers.get(i), i < row.length ? row[i] : null);
            }
            support.collectSchemaFields(context, rowMap);
            ParseSupport.ParsedRecordWriteParam writeParam = ParseSupport.ParsedRecordWriteParam.builder()
                    .context(context)
                    .writer(writer)
                    .row(rowMap)
                    .preserveLogicalRow(preserveLogicalRow)
                    .recordNo(recordNo)
                    .errorCode(ERROR_CODE_LINE_INVALID)
                    .rawRecord(rowMap)
                    .build();
            support.writeParsedRecord(writeParam);
        } catch (Exception exception) {
            SwallowedExceptionLogger.warn(DelimitedFormatParser.class, "catch:Exception", exception);

            support.recordParseError(context, recordNo, ERROR_CODE_LINE_INVALID, exception.getMessage(), row);
        }
    }

    private record DelimitedParseOptions(
            Object templateConfig, int footerRows, int headerRows, boolean withHeader, boolean preserveLogicalRow) {}

    // CPD-ON
    private static CsvParserSettings buildSettings(String delimiter) {
        CsvParserSettings settings = new CsvParserSettings();
        settings.getFormat().setDelimiter(delimiter.isEmpty() ? ',' : delimiter.charAt(0));
        settings.getFormat().setQuote('"');
        settings.getFormat().setQuoteEscape('"');
        settings.setLineSeparatorDetectionEnabled(true);
        // headerRows / footerRows / schema fields 由本层按行逻辑处理，不让 Univocity 自动抽 header
        settings.setHeaderExtractionEnabled(false);
        settings.setSkipEmptyLines(true);
        // 任何字段长度 / 列数 的硬限都由 PreprocessStep.SPOOL_THRESHOLD_BYTES / ReceiveStep 的堆联动回退；
        // 解析器自身放开上限避免宽字段/宽表误拒
        settings.setMaxCharsPerColumn(-1);
        settings.setMaxColumns(MAX_COLUMNS);
        // 对齐原手写实现的 `current.toString().trim()` 语义
        settings.trimValues(true);
        return settings;
    }

    private static List<String> toHeaders(String[] row) {
        List<String> headers = new ArrayList<>(row.length);
        for (String value : row) {
            headers.add(value == null ? "" : value);
        }
        return headers;
    }

    /**
     * 表头存在性校验(仅 required 列):配了 {@code field_mappings} 时,每个 {@code required:true} 列的来源名 （{@code
     * name},兼容 {@code source}）必须出现在文件实际表头里;缺列即 fail-fast 报"缺哪列"。 可选列允许缺失。
     */
    private void validateRequiredHeaders(List<String> headers, Object templateConfig) {
        Object fieldMappings = support.templateFieldMappings(templateConfig);
        if (!(fieldMappings instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        Set<String> headerKeys = new HashSet<>();
        for (String h : headers) {
            headerKeys.add(ParseSupport.matchKey(h));
        }
        List<String> missing = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map) || !isRequired(map.get("required"))) {
                continue;
            }
            Object src = map.get("name") != null ? map.get("name") : map.get("source");
            if (src == null || !EmptyValues.hasText(String.valueOf(src))) {
                continue;
            }
            String rawSource = String.valueOf(src);
            String source = rawSource.trim();
            // 大小写/下划线容错:与 LOAD 的 from↔表头匹配一致
            String sourceMatchKey = ParseSupport.matchKey(source);
            if (!headerKeys.contains(sourceMatchKey)) {
                missing.add(source);
            }
        }
        if (!missing.isEmpty()) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    "error.import.parse.delimited_header_missing",
                    missing.toString(),
                    headers.toString());
        }
    }

    private static boolean isRequired(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value == null) {
            return false;
        }
        String rawText = String.valueOf(value);
        String text = rawText.trim();
        return "true".equalsIgnoreCase(text);
    }

    private static boolean isAllBlank(String[] row) {
        for (String value : row) {
            if (value != null && !value.trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private String resolveDelimiter(ImportPayload importPayload, Object templateConfigObject) {
        if (importPayload != null && EmptyValues.hasText(importPayload.delimiter())) {
            return importPayload.delimiter();
        }
        if (templateConfigObject instanceof Map<?, ?> templateConfig) {
            Object value = templateConfig.get("delimiter");
            if (value != null && EmptyValues.hasText(String.valueOf(value))) {
                return String.valueOf(value);
            }
        }
        return ",";
    }
}
