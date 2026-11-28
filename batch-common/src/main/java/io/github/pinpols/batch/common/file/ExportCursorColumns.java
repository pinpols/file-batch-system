package io.github.pinpols.batch.common.file;

import java.util.Map;

import io.github.pinpols.batch.common.jdbc.JdbcMappedSqlValidator;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Nullables;

/** 内置 Export 插件的游标字段、默认值与字段别名优先级。 */
public record ExportCursorColumns(String primary, String tiebreaker) {

    public static ExportCursorColumns jdbc(Map<?, ?> options) {
        String primary = text(options.get("detailOrderByColumn"));
        String tiebreaker = Nullables.coalesce(
                text(options.get("detailTiebreakerColumn")), text(options.get("detail_tiebreaker_column")));
        return new ExportCursorColumns(primary, tiebreaker);
    }

    public static ExportCursorColumns sql(Map<?, ?> options) {
        String primary = Nullables.coalesce(text(options.get("cursorColumn")), text(options.get("cursor_column")));
        String tiebreaker = Nullables.coalesce(
                text(options.get("cursorTiebreakerColumn")), text(options.get("cursor_tiebreaker_column")));
        return new ExportCursorColumns(Nullables.coalesce(primary, "id"), tiebreaker);
    }

    /** JDBC 规格仍保留原字段拼写，生成 SQL 时由 JDBC 标识符校验器统一处理。 */
    public void validateJdbc() {
        JdbcMappedSqlValidator.requireIdentifier(primary, "detailOrderByColumn");
        if (tiebreaker != null) {
            JdbcMappedSqlValidator.requireIdentifier(tiebreaker, "detailTiebreakerColumn");
            requireDistinct("detailTiebreakerColumn", "detailOrderByColumn");
        }
    }

    public ExportCursorColumns validatedSql() {
        String normalizedPrimary = JdbcMappedSqlValidator.requireIdentifier(primary, "cursorColumn");
        if (tiebreaker == null) {
            return new ExportCursorColumns(normalizedPrimary, null);
        }
        String normalizedTiebreaker = JdbcMappedSqlValidator.requireIdentifier(tiebreaker, "cursorTiebreakerColumn");
        requireDistinct("cursorTiebreakerColumn", "cursorColumn");
        return new ExportCursorColumns(normalizedPrimary, normalizedTiebreaker);
    }

    private void requireDistinct(String tiebreakerField, String primaryField) {
        if (tiebreaker.equalsIgnoreCase(primary)) {
            throw new IllegalArgumentException(tiebreakerField + " must differ from " + primaryField);
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String raw = String.valueOf(value);
        return EmptyValues.hasText(raw) ? raw.trim() : null;
    }
}
