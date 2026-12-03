package io.github.pinpols.batch.worker.imports.stage;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.enums.FileAuditOperationType;
import io.github.pinpols.batch.common.enums.OperationResult;
import io.github.pinpols.batch.common.logging.AuditLogConstants;
import io.github.pinpols.batch.common.service.DryRunGuard;
import io.github.pinpols.batch.worker.core.infrastructure.FileAuditParam;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileAuditRepository;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues;
import io.github.pinpols.batch.worker.imports.domain.ImportJobContext;
import io.github.pinpols.batch.worker.imports.domain.ImportStage;
import io.github.pinpols.batch.worker.imports.domain.ImportStageResult;

/**
 * Import pipeline 的 FEEDBACK 阶段（终止步骤）：汇总 parse/validate/load 各阶段的记录统计， 以 {@code IMPORT_FEEDBACK}
 * 操作类型写入审计日志，不做任何状态更新。
 *
 * <p>本步骤始终返回成功，是 Import pipeline 的最后一个阶段。
 */
@Component
public class FeedbackStep implements ImportStageStep {

    private final PlatformFileAuditRepository fileAudits;

    public FeedbackStep(PlatformFileAuditRepository fileAudits) {
        this.fileAudits = fileAudits;
    }

    @Override
    public ImportStage stage() {
        return ImportStage.FEEDBACK;
    }

    @Override
    public ImportStageResult execute(ImportJobContext context) {
        if (context == null) {
            return ImportStageResult.failure(stage(), "IMPORT_FEEDBACK_CONTEXT_MISSING", "context is required");
        }
        // ADR-026: 演练模式不写 audit 日志（避免污染实盘 file_audit 历史），直接返回 success。
        if (DryRunGuard.fromAttributes(context.getAttributes()).isDryRun()) {
            return ImportStageResult.success(stage());
        }
        FileAuditParam audit = buildFeedbackAudit(context);
        fileAudits.appendAudit(audit);
        return ImportStageResult.success(stage());
    }

    private FileAuditParam buildFeedbackAudit(ImportJobContext context) {
        Map<String, Object> attrs = context.getAttributes();
        Long fileId = PlatformRuntimeValues.toLong(attrs.get(PipelineRuntimeKeys.FILE_ID));
        Map<String, Object> detailSummary = new LinkedHashMap<>();
        detailSummary.put(PipelineRuntimeKeys.IMPORT_PARSED_COUNT, attrs.get(PipelineRuntimeKeys.IMPORT_PARSED_COUNT));
        detailSummary.put(
                PipelineRuntimeKeys.IMPORT_VALIDATED_COUNT, attrs.get(PipelineRuntimeKeys.IMPORT_VALIDATED_COUNT));
        detailSummary.put(PipelineRuntimeKeys.IMPORT_LOADED_COUNT, attrs.get(PipelineRuntimeKeys.IMPORT_LOADED_COUNT));
        detailSummary.put(
                PipelineRuntimeKeys.PIPELINE_INSTANCE_ID, attrs.get(PipelineRuntimeKeys.PIPELINE_INSTANCE_ID));
        FileAuditParam.FileAuditParamBuilder auditParam = FileAuditParam.builder()
                .fileId(fileId)
                .tenantId(context.getTenantId())
                .operationType(FileAuditOperationType.IMPORT_FEEDBACK.code())
                .operationResult(OperationResult.SUCCESS.code())
                .operatorType(AuditLogConstants.OPERATOR_TYPE_SYSTEM)
                .operatorId(context.getWorkerId());
        Object traceId = attrs.get(PipelineRuntimeKeys.TRACE_ID);
        String traceIdText = String.valueOf(traceId);
        return auditParam
                .traceId(traceIdText)
                .evidenceRef(null)
                .detailSummary(detailSummary)
                .build();
    }
}
