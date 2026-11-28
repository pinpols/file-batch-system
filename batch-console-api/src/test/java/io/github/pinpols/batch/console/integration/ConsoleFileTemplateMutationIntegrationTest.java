package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;

/**
 * 写路径端到端集成测试:POST /api/console/file-templates → batch.file_template_config。
 *
 * <p>守护:
 *
 * <ul>
 *   <li>合法 templateCode 写入数据库,charset/templateType/encryptType 字段透传
 *   <li>含空格 / 中文 templateCode → 400(@ValidResourceCode 拦截)
 *   <li>同 tenantId + templateCode 重复创建 → 唯一约束撞
 * </ul>
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("文件模板写路径: 编码格式校验,落库字段透传与唯一约束")
class ConsoleFileTemplateMutationIntegrationTest extends AbstractMutationIntegrationTest {

    private String body(String code) {
        return """
        {
          "tenantId": "int-ft-ta",
          "templateCode": "%s",
          "templateName": "integration test template",
          "templateType": "IMPORT",
          "bizType": "settlement",
          "fileFormatType": "DELIMITED",
          "charset": "UTF-8",
          "delimiter": ",",
          "encryptType": "NONE",
          "checksumType": "NONE",
          "compressType": "NONE",
          "streamingEnabled": false,
          "enabled": false,
          "version": 1
        }
        """.formatted(code).stripTrailing();
    }

    @Test
    @DisplayName("创建文件模板: 返回成功,落库的租户,编码,类型,字符集与加密方式与请求一致")
    void shouldCreateFileTemplateWithValidCode() {
        String code = "int_ft_create_" + System.currentTimeMillis();

        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-ft-" + code)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body(code))
                .exchange()
                .expectStatus()
                .isOk();

        String fileTemplateSnapshotSql = """
        select tenant_id, template_code, template_type, charset, encrypt_type
        from batch.file_template_config where template_code = ?
        """;
        var row = jdbcTemplate.queryForMap(fileTemplateSnapshotSql, code);
        assertThat(row).containsEntry("tenant_id", "int-ft-ta");
        assertThat(row).containsEntry("template_code", code);
        assertThat(row).containsEntry("template_type", "IMPORT");
        assertThat(row).containsEntry("charset", "UTF-8");
        assertThat(row).containsEntry("encrypt_type", "NONE");

        String deleteFileTemplateConfigSql = """
        delete from batch.file_template_config where template_code = ?
    """;
        jdbcTemplate.update(deleteFileTemplateConfigSql, code);
    }

    @Test
    @DisplayName("编码含空格: 返回校验错误且不落库")
    void shouldRejectInvalidTemplateCodeWithSpaces() {
        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-ft-bad-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body("q q q"))
                .exchange()
                .expectStatus()
                .isBadRequest()
                .expectBody(String.class)
                .value(b -> assertThat(b).contains("VALIDATION_ERROR"));

        String fileTemplateCountSql = """
        select count(*) from batch.file_template_config where template_code = ?
        """;
        Long cnt = jdbcTemplate.queryForObject(fileTemplateCountSql, Long.class, "q q q");
        assertThat(cnt).isZero();
    }

    @Test
    @DisplayName("编码为中文: 返回请求不合法")
    void shouldRejectChineseTemplateCode() {
        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-ft-bad-2")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body("中文模板"))
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    @DisplayName("编码重复: 第二次写入失败,不产生重复模板")
    void shouldRejectDuplicateTemplateCode() {
        String code = "int_ft_dup_" + System.currentTimeMillis();
        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-ft-dup-1-" + code)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body(code))
                .exchange()
                .expectStatus()
                .isOk();

        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-ft-dup-2-" + code)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body(code))
                .exchange()
                .expectStatus()
                .value(s -> assertThat(s).isIn(400, 409, 500));

        String deleteFileTemplateConfigSql = """
        delete from batch.file_template_config where template_code = ?
    """;
        jdbcTemplate.update(deleteFileTemplateConfigSql, code);
    }

    @Test
    @DisplayName("导出模板分页校验: 缺失游标投影拒绝落库,合法复合游标写入成功且非法更新不覆盖原行")
    void shouldValidateExportPaginationOnCreateAndUpdateOverHttp() {
        String badCode = "int_ft_exp_bad_" + System.currentTimeMillis();
        String badBody = """
        {
          "tenantId": "int-ft-ta",
          "templateCode": "%s",
          "templateName": "bad sql export",
          "templateType": "EXPORT",
          "bizType": "settlement",
          "fileFormatType": "DELIMITED",
          "charset": "UTF-8",
          "delimiter": ",",
          "encryptType": "NONE",
          "checksumType": "NONE",
          "compressType": "NONE",
          "exportDataRef": "sql_template_export",
          "defaultQuerySql": "select order_no from biz.orders where id > 0",
          "queryParamSchemaJson": "{}",
          "streamingEnabled": true,
          "enabled": true,
          "version": 1
        }
        """.formatted(badCode);

        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-exp-bad-" + badCode)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(badBody)
                .exchange()
                .expectStatus()
                .isBadRequest();

        Long badCount = jdbcTemplate.queryForObject(
                "select count(*) from batch.file_template_config where template_code = ?", Long.class, badCode);
        assertThat(badCount).isZero();

        String okCode = "int_ft_exp_ok_" + System.currentTimeMillis();
        String okBody = """
        {
          "tenantId": "int-ft-ta",
          "templateCode": "%s",
          "templateName": "good sql export",
          "templateType": "EXPORT",
          "bizType": "settlement",
          "fileFormatType": "DELIMITED",
          "charset": "UTF-8",
          "delimiter": ",",
          "encryptType": "NONE",
          "checksumType": "NONE",
          "compressType": "NONE",
          "exportDataRef": "sql_template_export",
          "defaultQuerySql": "select event_time, seq_id, order_no from biz.orders where tenant_id = :tenantId",
          "queryParamSchemaJson": "{\\"sqlTemplateExport\\":{\\"cursorColumn\\":\\"event_time\\",\\"cursorTiebreakerColumn\\":\\"seq_id\\"}}",
          "streamingEnabled": true,
          "enabled": true,
          "version": 1
        }
        """.formatted(okCode);

        client.post()
                .uri("/api/console/file-templates")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-exp-ok-" + okCode)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(okBody)
                .exchange()
                .expectStatus()
                .isOk();

        Long okId = jdbcTemplate.queryForObject(
                "select id from batch.file_template_config where template_code = ?", Long.class, okCode);
        assertThat(okId).isNotNull();

        String invalidUpdate = """
        {
          "tenantId": "int-ft-ta",
          "queryParamSchemaJson": "{\\"sqlTemplateExport\\":{\\"cursorColumn\\":\\"event_time\\",\\"cursorTiebreakerColumn\\":\\"EVENT_TIME\\"}}"
        }
        """;
        client.put()
                .uri("/api/console/file-templates/" + okId)
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "idem-exp-upd-bad-" + okCode)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(invalidUpdate)
                .exchange()
                .expectStatus()
                .isBadRequest();

        String persistedSchema = jdbcTemplate.queryForObject(
                "select query_param_schema::text from batch.file_template_config where id = ?", String.class, okId);
        assertThat(persistedSchema).contains("seq_id");

        jdbcTemplate.update("delete from batch.file_template_config where template_code = ?", okCode);
    }
}
