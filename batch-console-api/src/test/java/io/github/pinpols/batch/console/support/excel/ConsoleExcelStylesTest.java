package io.github.pinpols.batch.console.support.excel;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;

import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("控制台 Excel 样式工具测试")
class ConsoleExcelStylesTest {

    @Test
    @DisplayName("校验页标签色应保持错误红 TAB_COLOR_ERROR 不被指南灰覆盖")
    void shouldKeepErrorTabColorOnValidationSheet() throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            ConsoleExcelStyles.createValidationSheet(workbook);

            XSSFSheet sheet = workbook.getSheet(ConsoleExcelStyles.SHEET_NAME_VALIDATION);
            assertThat(sheet).isNotNull();
            XSSFColor tabColor = sheet.getTabColor();
            assertThat(tabColor).isNotNull();
            assertThat(tabColor.getRGB())
                    .containsExactly(
                            (byte) ((ConsoleExcelStyles.TAB_COLOR_ERROR >>> 16) & 0xFF),
                            (byte) ((ConsoleExcelStyles.TAB_COLOR_ERROR >>> 8) & 0xFF),
                            (byte) (ConsoleExcelStyles.TAB_COLOR_ERROR & 0xFF));
        }
    }
}
