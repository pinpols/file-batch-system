package io.github.pinpols.batch.common.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Export 游标列解析与校验: 别名优先级、默认值、标识符与大小写无关互异性")
class ExportCursorColumnsTest {

    @Test
    @DisplayName("JDBC 游标优先读取 CamelCase 后缀，空串时回退下划线别名")
    void shouldPreferCamelCaseAndFallbackWhenBlank_forJdbc() {
        Map<String, Object> camelWins = new LinkedHashMap<>();
        camelWins.put("detailOrderByColumn", "event_time");
        camelWins.put("detailTiebreakerColumn", "detail_id");
        camelWins.put("detail_tiebreaker_column", "legacy_id");

        ExportCursorColumns first = ExportCursorColumns.jdbc(camelWins);
        first.validateJdbc();
        assertThat(first.primary()).isEqualTo("event_time");
        assertThat(first.tiebreaker()).isEqualTo("detail_id");

        Map<String, Object> blankFallback = new LinkedHashMap<>();
        blankFallback.put("detailOrderByColumn", "event_time");
        blankFallback.put("detailTiebreakerColumn", "   ");
        blankFallback.put("detail_tiebreaker_column", "detail_id");

        ExportCursorColumns second = ExportCursorColumns.jdbc(blankFallback);
        second.validateJdbc();
        assertThat(second.tiebreaker()).isEqualTo("detail_id");
    }

    @Test
    @DisplayName("SQL 游标默认主列 id，优先 CamelCase 并在空串时回退下划线别名")
    void shouldDefaultToIdAndFallbackWhenBlank_forSql() {
        ExportCursorColumns defaulted = ExportCursorColumns.sql(Map.of()).validatedSql();
        assertThat(defaulted.primary()).isEqualTo("id");
        assertThat(defaulted.tiebreaker()).isNull();

        Map<String, Object> blankFallback = new LinkedHashMap<>();
        blankFallback.put("cursorColumn", " ");
        blankFallback.put("cursor_column", "Event_Time");
        blankFallback.put("cursorTiebreakerColumn", "");
        blankFallback.put("cursor_tiebreaker_column", "Seq_Id");

        ExportCursorColumns resolved = ExportCursorColumns.sql(blankFallback).validatedSql();
        assertThat(resolved.primary()).isEqualTo("event_time");
        assertThat(resolved.tiebreaker()).isEqualTo("seq_id");
    }

    @Test
    @DisplayName("主次游标大小写无关同名或非法标识符均被拒绝")
    void shouldRejectDuplicateCaseInsensitiveOrInvalidIdentifier() {
        ExportCursorColumns dupJdbc = ExportCursorColumns.jdbc(Map.of(
                "detailOrderByColumn", "id",
                "detailTiebreakerColumn", "ID"));
        assertThatThrownBy(dupJdbc::validateJdbc)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailTiebreakerColumn must differ from detailOrderByColumn");

        ExportCursorColumns dupSql = ExportCursorColumns.sql(Map.of(
                "cursorColumn", "event_time",
                "cursorTiebreakerColumn", "EVENT_TIME"));
        assertThatThrownBy(dupSql::validatedSql)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cursorTiebreakerColumn must differ from cursorColumn");

        ExportCursorColumns badIdent = ExportCursorColumns.sql(Map.of("cursorColumn", "id; drop table orders"));
        assertThatThrownBy(badIdent::validatedSql)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("invalid characters");
    }
}
