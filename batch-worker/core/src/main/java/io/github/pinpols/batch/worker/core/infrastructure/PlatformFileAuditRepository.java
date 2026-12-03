package io.github.pinpols.batch.worker.core.infrastructure;

import static io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues.defaultText;
import static io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues.toJson;
import static io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues.truncate;

import org.springframework.stereotype.Repository;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.mapper.PlatformFileRuntimeMapper;
import io.github.pinpols.batch.worker.core.param.PlatformFileAuditInsertParam;
import io.github.pinpols.batch.worker.core.param.PlatformFileErrorInsertParam;

/** 文件错误记录与审计日志的数据访问协作者。 */
@Repository
@RequiredArgsConstructor
public class PlatformFileAuditRepository {

    /** 对应 file_error_record.error_message VARCHAR(1024)。 */
    private static final int ERROR_MESSAGE_MAX_LENGTH = 1024;

    /** 对应 file_error_record.source_column VARCHAR(256)。 */
    private static final int SOURCE_COLUMN_MAX_LENGTH = 256;

    private final PlatformFileRuntimeMapper mapper;

    public Long insertFileErrorRecord(FileErrorRecordParam param) {
        PlatformFileErrorInsertParam values = buildFileErrorInsertValues(param);
        mapper.insertFileErrorRecord(values);
        return values.getId();
    }

    private PlatformFileErrorInsertParam buildFileErrorInsertValues(FileErrorRecordParam param) {
        String tenantId = param.getTenantId();
        Long fileId = param.getFileId();
        Long pipelineInstanceId = param.getPipelineInstanceId();
        Long pipelineStepRunId = param.getPipelineStepRunId();
        Long recordNo = param.getRecordNo();
        String errorCode = param.getErrorCode();
        String errorMessage = truncate(param.getErrorMessage(), ERROR_MESSAGE_MAX_LENGTH);
        String errorStage = param.getErrorStage();
        boolean skipped = param.isSkipped();
        String skipAction = param.getSkipAction();
        String rawRecordJson = toJson(param.getRawRecord());
        Long sourceRowNum = param.getSourceRowNum();
        String sourceColumn = truncate(param.getSourceColumn(), SOURCE_COLUMN_MAX_LENGTH);
        return PlatformFileErrorInsertParam.builder()
                .tenantId(tenantId)
                .fileId(fileId)
                .pipelineInstanceId(pipelineInstanceId)
                .pipelineStepRunId(pipelineStepRunId)
                .recordNo(recordNo)
                .errorCode(errorCode)
                .errorMessage(errorMessage)
                .errorStage(errorStage)
                .isSkipped(skipped)
                .skipAction(skipAction)
                .rawRecordJson(rawRecordJson)
                .sourceRowNum(sourceRowNum)
                .sourceColumn(sourceColumn)
                .build();
    }

    public void appendAudit(FileAuditParam param) {
        boolean fileAuditParamIsIncomplete = param.getFileId() == null
                || !EmptyValues.hasText(param.getTenantId())
                || !EmptyValues.hasText(param.getOperationType())
                || !EmptyValues.hasText(param.getOperationResult());
        if (fileAuditParamIsIncomplete) {
            return;
        }
        String tenantId = param.getTenantId();
        Long fileId = param.getFileId();
        String operationType = param.getOperationType();
        String operationResult = param.getOperationResult();
        String operatorType = defaultText(param.getOperatorType(), "SYSTEM");
        String operatorId = param.getOperatorId();
        String traceId = param.getTraceId();
        String evidenceRef = param.getEvidenceRef();
        String detailSummaryJson = toJson(param.getDetailSummary());
        PlatformFileAuditInsertParam statementParams = PlatformFileAuditInsertParam.builder()
                .tenantId(tenantId)
                .fileId(fileId)
                .operationType(operationType)
                .operationResult(operationResult)
                .operatorType(operatorType)
                .operatorId(operatorId)
                .traceId(traceId)
                .evidenceRef(evidenceRef)
                .detailSummaryJson(detailSummaryJson)
                .build();
        mapper.insertFileAuditLog(statementParams);
    }
}
