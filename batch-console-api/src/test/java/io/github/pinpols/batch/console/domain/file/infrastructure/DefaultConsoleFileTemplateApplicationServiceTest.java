package io.github.pinpols.batch.console.domain.file.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.plugin.WorkerPluginIds;
import io.github.pinpols.batch.console.domain.file.application.FileTemplateMappingDraftCommand;
import io.github.pinpols.batch.console.domain.file.application.FileTemplateMappingDraftResult;
import io.github.pinpols.batch.console.domain.file.application.contract.request.FileTemplateCreateRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.FileTemplateUpdateRequest;
import io.github.pinpols.batch.console.domain.file.mapper.FileTemplateConfigMapper;
import io.github.pinpols.batch.console.domain.file.param.FileTemplateConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.view.FileTemplateConfigQueryView;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("文件模板应用服务: 映射草稿生成、更新与插件引用落库")
@ExtendWith(MockitoExtension.class)
class DefaultConsoleFileTemplateApplicationServiceTest {

    @Mock
    private FileTemplateConfigMapper mapper;

    @Mock
    private ConsoleTenantGuard tenantGuard;

    @Mock
    private ConsoleRequestMetadataResolver metadataResolver;

    private DefaultConsoleFileTemplateApplicationService service;

    @BeforeEach
    void setUp() {
        service = new DefaultConsoleFileTemplateApplicationService(
                mapper, tenantGuard, metadataResolver, new ObjectMapper());
    }

    @Test
    @DisplayName("导入方向映射草稿生成字段映射与查询参数结构")
    void draftMapping_generatesImportTemplateJson() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        FileTemplateMappingDraftCommand command = new FileTemplateMappingDraftCommand(
                "t1",
                "IMPORT",
                "biz",
                "orders",
                null,
                List.of("order_no"),
                null,
                null,
                List.of(new FileTemplateMappingDraftCommand.Field(
                        "orderNo", "order_no", null, "STRING", true, null, null)));

        FileTemplateMappingDraftResult response = service.draftMapping(command);

        assertThat(response.direction()).isEqualTo("IMPORT");
        assertThat(response.fieldMappingsJson())
                .contains("\"name\":\"orderNo\"")
                .contains("\"targetColumn\":\"order_no\"")
                .contains("\"required\":true");
        assertThat(response.queryParamSchemaJson())
                .contains("\"jdbcMappedImport\"")
                .contains("\"schema\":\"biz\"")
                .contains("\"table\":\"orders\"")
                .contains("\"conflictColumns\":[\"order_no\"]");
        assertThat(response.warnings()).isEmpty();
    }

    @Test
    @DisplayName("未知批次关系时导出草稿要求填写 SQL，但不把游标强加到文件字段")
    void draftMapping_exportRequiresScopedSqlWithoutAddingCursorToOutput() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        FileTemplateMappingDraftCommand command = new FileTemplateMappingDraftCommand(
                "t1",
                "EXPORT",
                "biz",
                "orders",
                null,
                List.of(),
                null,
                null,
                List.of(new FileTemplateMappingDraftCommand.Field("order_no", null, "Order", null, null, null, null)));
        FileTemplateMappingDraftResult response = service.draftMapping(command);
        assertThat(response.defaultQuerySql()).isNull();
        assertThat(response.warnings())
                .anySatisfy(warning -> assertThat(warning).contains(":tenantId", ":batchNo", "分页游标"));
        assertThat(response.fieldMappingsJson())
                .contains("\"sourceColumn\":\"order_no\"")
                .doesNotContain("\"sourceColumn\":\"id\"");
        assertThat(response.queryParamSchemaJson())
                .contains("\"cursorColumn\":\"id\"")
                .contains("\"csvColumns\":[{\"header\":\"Order\",\"source\":\"detail.order_no\"}]");
    }

    @Test
    @DisplayName("导出草稿保留用户指定查询并正确生成文件列")
    void draftMapping_exportExplicitSqlIsPreserved() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        var fields = List.of(new FileTemplateMappingDraftCommand.Field("id", null, null, null, null, null, null));
        var generated = new FileTemplateMappingDraftCommand(
                "t1", "EXPORT", null, "orders", null, List.of(), null, null, fields);
        assertThat(service.draftMapping(generated).defaultQuerySql()).isNull();
        assertThat(service.draftMapping(generated).queryParamSchemaJson())
                .contains("\"csvColumns\":[{\"header\":\"id\",\"source\":\"detail.id\"}]");
        var explicit = new FileTemplateMappingDraftCommand(
                "t1",
                "EXPORT",
                null,
                "orders",
                null,
                List.of(),
                null,
                "select id from special_orders where tenant_id = :tenantId and batch_no = :batchNo",
                fields);
        assertThat(service.draftMapping(explicit).defaultQuerySql())
                .isEqualTo("select id from special_orders where tenant_id = :tenantId and batch_no = :batchNo");
    }

    @Test
    @DisplayName("创建 JDBC 导出模板时在持久化前拒绝缺失的分页列")
    void shouldRejectMissingOrderColumn_whenCreatingJdbcExportTemplate() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));
        FileTemplateCreateRequest request = new FileTemplateCreateRequest();
        request.setTenantId("t1");
        request.setTemplateCode("EXP-ORDER");
        request.setTemplateName("Orders");
        request.setTemplateType("EXPORT");
        request.setFileFormatType("DELIMITED");
        request.setExportDataRef("jdbc_mapped_export");
        request.setQueryParamSchemaJson("""
                {"jdbcMappedExport":{"batchTable":"orders","detailTable":"order_lines"}}
                """);

        assertThatThrownBy(() -> service.create(request)).isInstanceOf(BizException.class);
        verify(mapper, never()).upsertFileTemplateConfig(any());
    }

    @Test
    @DisplayName("创建导出模板时拒绝主次游标同名、非法标识符及未投影的次游标列")
    void shouldRejectInvalidExportPaginationVariants_whenCreatingTemplate() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));

        FileTemplateCreateRequest dupJdbc = exportCreateRequest("jdbc_mapped_export", """
                {"jdbcMappedExport":{"detailOrderByColumn":"id","detailTiebreakerColumn":"ID"}}
                """, null);
        assertThatThrownBy(() -> service.create(dupJdbc)).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getMessage()).isEqualTo("error.file_template.export_cursor_columns");
            assertThat(ex.getMessageArgs()).hasSize(1);
            assertThat(String.valueOf(ex.getMessageArgs()[0])).contains("detailTiebreakerColumn");
        });

        FileTemplateCreateRequest badIdent = exportCreateRequest(
                "sql_template_export", """
                {"sqlTemplateExport":{"cursorColumn":"id;drop"}}
                """, "select id from biz.orders where tenant_id = :tenantId");
        assertThatThrownBy(() -> service.create(badIdent)).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getMessage()).isEqualTo("error.file_template.export_cursor_columns");
            assertThat(String.valueOf(ex.getMessageArgs()[0])).contains("cursorColumn");
        });

        FileTemplateCreateRequest missingTiebreakerProjection = exportCreateRequest(
                "sql_template_export", """
                {"sqlTemplateExport":{"cursorColumn":"event_time","cursorTiebreakerColumn":"seq_id"}}
                """, "select event_time, order_no from biz.orders where tenant_id = :tenantId");
        assertThatThrownBy(() -> service.create(missingTiebreakerProjection))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getMessage()).isEqualTo("error.file_template.export_cursor_projection");
                    assertThat(ex.getMessageArgs()).containsExactly("seq_id");
                });

        verify(mapper, never()).upsertFileTemplateConfig(any());
    }

    @Test
    @DisplayName("历史无效导出模板允许关闭和修改无关属性，重新启用或修改分页配置时被拒绝")
    void shouldAllowDisablingAndUnrelatedEditOfLegacyInvalidExport_butRejectEnabling() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));
        FileTemplateConfigQueryView legacyInvalid = FileTemplateConfigQueryView.builder()
                .id(10L)
                .templateCode("EXP-LEGACY")
                .version(1)
                .templateName("legacy")
                .templateType("EXPORT")
                .fileFormatType("DELIMITED")
                .exportDataRef("jdbc_mapped_export")
                .queryParamSchema("{\"jdbcMappedExport\":{\"batchTable\":\"orders\"}}")
                .enabled(false)
                .build();
        when(mapper.selectByIdForUpdate("t1", 10L)).thenReturn(legacyInvalid);
        when(mapper.selectById("t1", 10L)).thenReturn(legacyInvalid);

        FileTemplateUpdateRequest rename = new FileTemplateUpdateRequest();
        rename.setTenantId("t1");
        rename.setTemplateName("legacy-renamed");
        service.update(10L, rename);
        verify(mapper).upsertFileTemplateConfig(any());

        assertThatThrownBy(() -> service.toggle(10L, "t1", true)).isInstanceOf(BizException.class);
        verify(mapper, never()).toggleEnabledIfUnchanged(any());
    }

    @Test
    @DisplayName("自定义导出插件与合法单列/复合游标模板允许创建")
    void shouldAllowCustomPluginAndValidExportPagination_whenCreatingTemplate() {
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));
        FileTemplateConfigQueryView saved = FileTemplateConfigQueryView.builder()
                .id(1L)
                .templateCode("EXP-OK")
                .version(1)
                .templateType("EXPORT")
                .enabled(true)
                .build();
        when(mapper.selectByUniqueKey("t1", "EXP-OK", 1)).thenReturn(null, saved, null, saved);

        FileTemplateCreateRequest custom = exportCreateRequest("custom_export_plugin", "{}", null);
        custom.setTemplateCode("EXP-OK");
        service.create(custom);

        FileTemplateCreateRequest validSql = exportCreateRequest(
                "sql_template_export",
                """
                {"sql_template_export":{"cursor_column":"event_time","cursor_tiebreaker_column":"seq_id"}}
                """,
                "select event_time, seq_id, order_no from biz.orders where tenant_id = :tenantId");
        validSql.setTemplateCode("EXP-OK");
        service.create(validSql);

        verify(mapper, times(2)).upsertFileTemplateConfig(any());
    }

    private static FileTemplateCreateRequest exportCreateRequest(String exportRef, String schemaJson, String sql) {
        FileTemplateCreateRequest request = new FileTemplateCreateRequest();
        request.setTenantId("t1");
        request.setTemplateCode("EXP-ORDER");
        request.setTemplateName("Orders");
        request.setTemplateType("EXPORT");
        request.setFileFormatType("DELIMITED");
        request.setExportDataRef(exportRef);
        request.setQueryParamSchemaJson(schemaJson);
        request.setDefaultQuerySql(sql);
        request.setEnabled(true);
        return request;
    }

    @Test
    @DisplayName("更新模板时持久化加载与导出插件引用")
    void update_shouldPersistPluginRefs() {
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        FileTemplateConfigQueryView existing = FileTemplateConfigQueryView.builder()
                .templateCode("IMP-ORDER")
                .version(1)
                .templateName("orders")
                .templateType("IMPORT")
                .bizType("demo")
                .fileFormatType("DELIMITED")
                .charset("UTF-8")
                .targetCharset("UTF-8")
                .withBom(false)
                .recordLength(0)
                .headerRows(1)
                .footerRows(0)
                .checksumType("NONE")
                .compressType("NONE")
                .encryptType("NONE")
                .streamingEnabled(true)
                .pageSize(1000)
                .fetchSize(1000)
                .chunkSize(500)
                .previewMaskingEnabled(false)
                .errorLineMaskingEnabled(false)
                .logMaskingEnabled(false)
                .contentEncryptionEnabled(false)
                .downloadRequiresApproval(false)
                .enabled(true)
                .build();
        when(mapper.selectByIdForUpdate("t1", 1L)).thenReturn(existing);
        when(mapper.selectById("t1", 1L)).thenReturn(existing);
        FileTemplateUpdateRequest request = new FileTemplateUpdateRequest();
        request.setTenantId("t1");
        request.setLoadTargetRef("jdbc_mapped");
        request.setExportDataRef(WorkerPluginIds.EXPORT_DATA_SQL_TEMPLATE);

        service.update(1L, request);

        ArgumentCaptor<FileTemplateConfigUpsertParam> captor =
                ArgumentCaptor.forClass(FileTemplateConfigUpsertParam.class);
        verify(mapper).upsertFileTemplateConfig(captor.capture());
        assertThat(captor.getValue().getPluginRefs().getLoadTargetRef()).isEqualTo("jdbc_mapped");
        assertThat(captor.getValue().getPluginRefs().getExportDataRef())
                .isEqualTo(WorkerPluginIds.EXPORT_DATA_SQL_TEMPLATE);
    }

    @Test
    @DisplayName("更新时忽略传入版本号并就地更新既有行")
    void update_shouldIgnoreIncomingVersionAndPinToExistingRow() {
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "t1", "tester", "idem-1", "127.0.0.1"));
        // #9 (adv-review 2026-07-13):update 携带新 version 不得改 upsert 的 version 键,
        // 否则 on conflict(tenant,code,version)不命中 path id 的现有行 → INSERT 幽灵行(新 id),
        // 而回读仍按旧 id 取回陈旧行。此处断言 upsert 用的是现有行的 version(1),回读按 path id。
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        FileTemplateConfigQueryView existing = FileTemplateConfigQueryView.builder()
                .templateCode("IMP-ORDER")
                .version(1)
                .templateName("orders")
                .enabled(true)
                .build();
        when(mapper.selectByIdForUpdate("t1", 1L)).thenReturn(existing);
        when(mapper.selectById("t1", 1L)).thenReturn(existing);
        FileTemplateUpdateRequest request = new FileTemplateUpdateRequest();
        request.setTenantId("t1");
        request.setVersion(9);
        request.setTemplateName("orders-renamed");

        service.update(1L, request);

        ArgumentCaptor<FileTemplateConfigUpsertParam> captor =
                ArgumentCaptor.forClass(FileTemplateConfigUpsertParam.class);
        verify(mapper).upsertFileTemplateConfig(captor.capture());
        assertThat(captor.getValue().getBasicInfo().getVersion()).isEqualTo(1);
        // 回读按 path id 命中被就地更新的同一行(而非幽灵新行)。
        verify(mapper).selectByIdForUpdate("t1", 1L);
        verify(mapper).selectById("t1", 1L);
    }
}
