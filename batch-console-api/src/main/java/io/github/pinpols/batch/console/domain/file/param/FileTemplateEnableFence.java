package io.github.pinpols.batch.console.domain.file.param;

/** 启用前已经校验过的模板格式和导出查询快照。 */
public record FileTemplateEnableFence(
        String tenantId,
        Long id,
        String templateType,
        String fileFormatType,
        String fieldMappingsJson,
        String exportDataRef,
        String defaultQuerySql,
        String queryParamSchemaJson) {}
