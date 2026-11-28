package io.github.pinpols.batch.console.domain.file.support;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import io.github.pinpols.batch.common.enums.FileTemplateType;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.file.ExportCursorColumns;
import io.github.pinpols.batch.common.plugin.WorkerPluginIds;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.console.domain.file.param.FileTemplateConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.view.FileTemplateConfigQueryView;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;

/** Console 入口对内置 Export 插件的有效分页配置进行静态校验。 */
public final class ExportTemplatePagination {

    private static final String QUERY_SCHEMA = "query_param_schema";
    private static final String QUERY_SQL = "default_query_sql";
    private static final String JSON_ERROR = "error.file_template.export_query_schema";
    private static final String CURSOR_ERROR = "error.file_template.export_cursor_columns";
    private static final String PROJECTION_ERROR = "error.file_template.export_cursor_projection";
    private static final String SQL_REQUIRED = "error.file_template.export_sql_required";

    private ExportTemplatePagination() {}

    public static boolean isExportTemplate(String type) {
        return FileTemplateType.EXPORT.code().equalsIgnoreCase(type)
                || FileTemplateType.SHARED.code().equalsIgnoreCase(type);
    }

    public static void validate(FileTemplateConfigUpsertParam param, FileTemplateConfigQueryView existing) {
        FileTemplateConfigUpsertParam.PluginRefs pluginRefs = param.getPluginRefs();
        FileTemplateConfigUpsertParam.QueryOptions query = param.getQuery();
        FileTemplateConfigUpsertParam.BasicInfo basic = param.getBasicInfo();
        validate(
                basic.getTemplateType(),
                pluginRefs == null ? null : pluginRefs.getExportDataRef(),
                query.getQueryParamSchemaJson(),
                query.getDefaultQuerySql(),
                basic.getEnabled(),
                existing);
    }

    public static void validateEnabling(FileTemplateConfigQueryView existing) {
        validate(
                existing.templateType(),
                existing.exportDataRef(),
                existing.queryParamSchema(),
                existing.defaultQuerySql(),
                true,
                null);
    }

    public static void validate(
            String type,
            String exportRef,
            Object schema,
            String sql,
            Boolean enabled,
            FileTemplateConfigQueryView existing) {
        Issue issue = issue(type, exportRef, schema, sql, enabled, existing);
        if (issue != null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, issue.messageKey(), issue.detail());
        }
    }

    public static Issue issue(
            String type,
            String exportRef,
            Object schema,
            String sql,
            Boolean enabled,
            FileTemplateConfigQueryView existing) {
        if (!isExportTemplate(type)) {
            return null;
        }
        Selection current;
        try {
            current = selection(exportRef, schema, sql);
        } catch (IllegalArgumentException invalidJson) {
            return new Issue(QUERY_SCHEMA, JSON_ERROR, "query_param_schema must be valid JSON");
        }
        if (current == null) {
            return null;
        }
        boolean enabling = Boolean.TRUE.equals(enabled) && existing != null && !Boolean.TRUE.equals(existing.enabled());
        if (!enabling && samePagination(existing, current)) {
            return null;
        }
        return current.issue();
    }

    private static boolean samePagination(FileTemplateConfigQueryView existing, Selection current) {
        if (existing == null || !isExportTemplate(existing.templateType())) {
            return false;
        }
        try {
            Selection existingSelection =
                    selection(existing.exportDataRef(), existing.queryParamSchema(), existing.defaultQuerySql());
            return current.equals(existingSelection);
        } catch (IllegalArgumentException invalidExisting) {
            return false;
        }
    }

    private static Selection selection(String exportRef, Object rawSchema, String sql) {
        Map<?, ?> schema = asMap(rawSchema);
        Object nested = schema.get("export_data_ref");
        String resolved = EmptyValues.hasText(exportRef)
                ? exportRef.trim()
                : Objects.toString(nested, "").trim();
        if (WorkerPluginIds.EXPORT_DATA_JDBC_MAPPED.equalsIgnoreCase(resolved)) {
            Object rawOption = schema.get("jdbcMappedExport");
            Map<?, ?> options = rawOption instanceof Map<?, ?> map ? map : Map.of();
            ExportCursorColumns cursor = ExportCursorColumns.jdbc(options);
            return new Selection("jdbcMappedExport", cursor, null);
        }
        if (WorkerPluginIds.EXPORT_DATA_SQL_TEMPLATE.equalsIgnoreCase(resolved)) {
            Object rawOption = Nullables.coalesce(schema.get("sqlTemplateExport"), schema.get("sql_template_export"));
            Map<?, ?> sqlOptions = asMap(rawOption);
            ExportCursorColumns cursor = ExportCursorColumns.sql(sqlOptions);
            return new Selection("sqlTemplateExport", cursor, sql);
        }
        return null;
    }

    private static Map<?, ?> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map;
        }
        if (value == null || !EmptyValues.hasText(value.toString())) {
            return Map.of();
        }
        Object parsed = JsonUtils.fromJson(value.toString(), Object.class);
        return parsed instanceof Map<?, ?> map ? map : Map.of();
    }

    public record Issue(String column, String messageKey, String detail) {
        public String workbookMessage() {
            return PROJECTION_ERROR.equals(messageKey) ? QUERY_SQL + " must project cursor column " + detail : detail;
        }
    }

    private record Selection(String optionsKey, ExportCursorColumns cursor, String sql) {

        private Issue issue() {
            try {
                if ("jdbcMappedExport".equals(optionsKey)) {
                    cursor.validateJdbc();
                    return null;
                }
                return sqlIssue(cursor.validatedSql());
            } catch (IllegalArgumentException invalidColumns) {
                return new Issue(
                        QUERY_SCHEMA,
                        CURSOR_ERROR,
                        QUERY_SCHEMA + "." + optionsKey + "." + invalidColumns.getMessage());
            }
        }

        private Issue sqlIssue(ExportCursorColumns validated) {
            if (!EmptyValues.hasText(sql)) {
                return new Issue(QUERY_SQL, SQL_REQUIRED, QUERY_SQL + " is required");
            }
            if (projectionDefinitelyOmits(validated.primary())) {
                return new Issue(QUERY_SQL, PROJECTION_ERROR, validated.primary());
            }
            if (validated.tiebreaker() != null && projectionDefinitelyOmits(validated.tiebreaker())) {
                return new Issue(QUERY_SQL, PROJECTION_ERROR, validated.tiebreaker());
            }
            return null;
        }

        private boolean projectionDefinitelyOmits(String column) {
            try {
                if (!(CCJSqlParserUtil.parse(sql) instanceof PlainSelect select)) {
                    return false;
                }
                for (SelectItem<?> item : select.getSelectItems()) {
                    String name = projectedName(item);
                    if (name == null || name.equals(column)) {
                        return false;
                    }
                }
                return true;
            } catch (JSQLParserException unsupportedSyntax) {
                // 语法兼容性及无法静态确认的投影由各入口的 SQL 规则和 Worker 处理。
                return false;
            }
        }

        private static String projectedName(SelectItem<?> item) {
            String label = item.getAliasName();
            if (label == null && item.getExpression() instanceof Column column) {
                label = column.getColumnName();
            }
            if (label == null) {
                return null;
            }
            if (label.startsWith("\"") && label.endsWith("\"")) {
                return label.substring(1, label.length() - 1);
            }
            return label.toLowerCase(Locale.ROOT);
        }
    }
}
