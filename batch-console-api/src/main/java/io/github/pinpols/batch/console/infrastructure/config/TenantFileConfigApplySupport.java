package io.github.pinpols.batch.console.infrastructure.config;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.FileChannelSpec;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.FileTemplateSpec;
import io.github.pinpols.batch.console.domain.file.mapper.FileChannelConfigMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FileTemplateConfigMapper;
import io.github.pinpols.batch.console.domain.file.param.FileChannelConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.param.FileTemplateConfigUpsertParam;
import io.github.pinpols.batch.console.domain.file.support.ExportTemplatePagination;
import io.github.pinpols.batch.console.domain.file.support.FixedWidthMappingValidation;
import io.github.pinpols.batch.console.domain.file.support.ImportEncryptTypeValidation;
import io.github.pinpols.batch.console.domain.file.view.FileChannelConfigQueryView;
import io.github.pinpols.batch.console.domain.file.view.FileTemplateConfigQueryView;

/** 租户初始化中的文件渠道与文件模板持久化协作者。 */
@Component
@RequiredArgsConstructor
final class TenantFileConfigApplySupport {

    private final FileChannelConfigMapper fileChannelConfigMapper;
    private final FileTemplateConfigMapper fileTemplateConfigMapper;
    private final ObjectMapper objectMapper;

    void validateTemplate(FileTemplateSpec spec) {
        FixedWidthMappingValidation.validate(
                objectMapper,
                Nullables.coalesce(spec.getEnabled(), true),
                spec.getTemplateType(),
                spec.getFileFormatType(),
                spec.getFieldMappingsJson());
        ExportTemplatePagination.validate(
                spec.getTemplateType(),
                null,
                spec.getQueryParamSchemaJson(),
                spec.getDefaultQuerySql(),
                spec.getEnabled(),
                null);
    }

    FileChannelConfigQueryView findChannel(String tenantId, FileChannelSpec spec) {
        return fileChannelConfigMapper.selectByUniqueKey(tenantId, spec.getChannelCode());
    }

    void upsertChannel(String tenantId, FileChannelSpec spec, String operator) {
        FileChannelConfigUpsertParam param = new FileChannelConfigUpsertParam();
        param.setTenantId(tenantId);
        param.setChannelCode(spec.getChannelCode());
        param.setChannelName(spec.getChannelName());
        param.setChannelType(spec.getChannelType());
        param.setTargetEndpoint(spec.getTargetEndpoint());
        param.setAuthType(spec.getAuthType());
        param.setConfigJson(spec.getConfigJson());
        param.setReceiptPolicy(spec.getReceiptPolicy());
        param.setTimeoutSeconds(spec.getTimeoutSeconds());
        param.setEnabled(Nullables.coalesce(spec.getEnabled(), true));
        param.setCreatedBy(operator);
        param.setUpdatedBy(operator);
        fileChannelConfigMapper.upsertFileChannelConfig(param);
    }

    FileTemplateConfigQueryView findTemplate(String tenantId, FileTemplateSpec spec) {
        String templateCode = spec.getTemplateCode();
        Integer templateVersion = Nullables.coalesce(spec.getVersion(), 1);
        return fileTemplateConfigMapper.selectByUniqueKey(tenantId, templateCode, templateVersion);
    }

    void upsertTemplate(String tenantId, FileTemplateSpec spec, String operator) {
        FileTemplateConfigUpsertParam param = new FileTemplateConfigUpsertParam();
        param.setTenantId(tenantId);
        param.setTemplateCode(spec.getTemplateCode());

        param.setBasicInfo(toBasicInfo(spec));
        param.setFormat(toFormatOptions(spec));
        param.setQuery(toQueryOptions(spec));
        param.setRuntime(toRuntimeOptions(spec));
        param.setSecurity(toSecurityOptions(spec));

        FileTemplateConfigUpsertParam.AuditOptions audit = new FileTemplateConfigUpsertParam.AuditOptions();
        audit.setCreatedBy(operator);
        audit.setUpdatedBy(operator);
        param.setAudit(audit);
        ImportEncryptTypeValidation.validate(fileTemplateConfigMapper, tenantId, param);
        fileTemplateConfigMapper.upsertFileTemplateConfig(param);
    }

    private FileTemplateConfigUpsertParam.BasicInfo toBasicInfo(FileTemplateSpec spec) {
        FileTemplateConfigUpsertParam.BasicInfo basicInfo = new FileTemplateConfigUpsertParam.BasicInfo();
        basicInfo.setTemplateName(spec.getTemplateName());
        basicInfo.setTemplateType(spec.getTemplateType());
        basicInfo.setBizType(spec.getBizType());
        basicInfo.setEnabled(Nullables.coalesce(spec.getEnabled(), true));
        basicInfo.setVersion(Nullables.coalesce(spec.getVersion(), 1));
        basicInfo.setDescription(spec.getDescription());
        return basicInfo;
    }

    private FileTemplateConfigUpsertParam.FormatOptions toFormatOptions(FileTemplateSpec spec) {
        FileTemplateConfigUpsertParam.FormatOptions format = new FileTemplateConfigUpsertParam.FormatOptions();
        format.setFileFormatType(spec.getFileFormatType());
        format.setCharset(spec.getCharset());
        format.setTargetCharset(spec.getTargetCharset());
        format.setWithBom(spec.getWithBom());
        format.setLineSeparator(spec.getLineSeparator());
        format.setDelimiter(spec.getDelimiter());
        format.setQuoteChar(spec.getQuoteChar());
        format.setEscapeChar(spec.getEscapeChar());
        format.setRecordLength(spec.getRecordLength());
        format.setHeaderRows(spec.getHeaderRows());
        format.setFooterRows(spec.getFooterRows());
        format.setHeaderTemplateJson(spec.getHeaderTemplateJson());
        format.setTrailerTemplateJson(spec.getTrailerTemplateJson());
        format.setChecksumType(spec.getChecksumType());
        format.setCompressType(spec.getCompressType());
        format.setEncryptType(spec.getEncryptType());
        format.setNamingRule(spec.getNamingRule());
        format.setFieldMappingsJson(spec.getFieldMappingsJson());
        format.setValidationRuleSetJson(spec.getValidationRuleSetJson());
        return format;
    }

    private FileTemplateConfigUpsertParam.QueryOptions toQueryOptions(FileTemplateSpec spec) {
        FileTemplateConfigUpsertParam.QueryOptions query = new FileTemplateConfigUpsertParam.QueryOptions();
        query.setDefaultQueryCode(spec.getDefaultQueryCode());
        query.setDefaultQuerySql(spec.getDefaultQuerySql());
        query.setQueryParamSchemaJson(spec.getQueryParamSchemaJson());
        return query;
    }

    private FileTemplateConfigUpsertParam.RuntimeOptions toRuntimeOptions(FileTemplateSpec spec) {
        FileTemplateConfigUpsertParam.RuntimeOptions runtime = new FileTemplateConfigUpsertParam.RuntimeOptions();
        runtime.setStreamingEnabled(spec.getStreamingEnabled());
        runtime.setPageSize(spec.getPageSize());
        runtime.setFetchSize(spec.getFetchSize());
        runtime.setChunkSize(spec.getChunkSize());
        return runtime;
    }

    private FileTemplateConfigUpsertParam.SecurityOptions toSecurityOptions(FileTemplateSpec spec) {
        FileTemplateConfigUpsertParam.SecurityOptions security = new FileTemplateConfigUpsertParam.SecurityOptions();
        security.setPreviewMaskingEnabled(spec.getPreviewMaskingEnabled());
        security.setErrorLineMaskingEnabled(spec.getErrorLineMaskingEnabled());
        security.setLogMaskingEnabled(spec.getLogMaskingEnabled());
        security.setContentEncryptionEnabled(spec.getContentEncryptionEnabled());
        security.setEncryptionKeyRef(spec.getEncryptionKeyRef());
        security.setDownloadRequiresApproval(spec.getDownloadRequiresApproval());
        security.setMaskingRuleSet(spec.getMaskingRuleSet());
        return security;
    }
}
