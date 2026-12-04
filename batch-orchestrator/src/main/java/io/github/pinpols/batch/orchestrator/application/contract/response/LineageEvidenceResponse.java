package io.github.pinpols.batch.orchestrator.application.contract.response;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

import lombok.Builder;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.SensitiveEvidenceMasking;

/** BFS 结果版本的固定证据契约，只有文件 metadata 保留动态 JSON。 */
public record LineageEvidenceResponse(
        ResultVersion resultVersion,
        JobInstance jobInstance,
        List<PipelineInstance> pipelineInstances,
        List<FileRecord> fileRecords,
        List<DispatchRecord> dispatchRecords,
        LineageCoverage coverage) {

    @Builder
    public record LineageCoverage(
            String scope,
            Long resultVersionId,
            LineageSources sources,
            boolean jobInstanceFound,
            Long payloadFileId,
            boolean payloadFileResolved,
            int pipelineInstanceCount,
            int fileRecordCount,
            int dispatchRecordCount,
            List<String> knownGaps) {}

    public record LineageSources(
            String resultVersion,
            String jobInstance,
            String pipelineInstances,
            String fileRecords,
            String dispatchRecords) {}

    /** JobInstance 的固定证据字段；数据库投影列保持 snake_case；响应键为 camelCase。 */
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JobInstance(
            Long id,
            String tenantId,
            String jobCode,
            LocalDate bizDate,
            String instanceStatus,
            Integer runAttempt,
            String traceId,
            Long relatedFileId,
            Long parentInstanceId,
            Long replaySessionId,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt,
            Instant updatedAt) {}

    /** PipelineInstance 的固定证据字段；数据库投影列保持 snake_case；响应键为 camelCase。 */
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PipelineInstance(
            Long id,
            String tenantId,
            String jobCode,
            String pipelineType,
            Long fileId,
            Long relatedJobInstanceId,
            String currentStage,
            String lastSuccessStage,
            String runStatus,
            String traceId,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt,
            Instant updatedAt) {}

    /** FileRecord 的固定证据字段；数据库投影列保持 snake_case；响应键为 camelCase。 */
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FileRecord(
            Long id,
            String tenantId,
            String fileCode,
            String bizType,
            String fileCategory,
            String fileName,
            String fileFormatType,
            Long fileSizeBytes,
            String checksumType,
            String checksumValue,
            String storageType,
            String storageBucket,
            String storagePath,
            String fileStatus,
            LocalDate bizDate,
            String traceId,
            Map<String, Object> metadataJson,
            Instant createdAt,
            Instant updatedAt) {
        public FileRecord {
            storagePath = SensitiveEvidenceMasking.maskText(storagePath);
            metadataJson = SensitiveEvidenceMasking.maskMetadata(metadataJson);
        }
    }

    /** DispatchRecord 的固定证据字段；数据库投影列保持 snake_case；响应键为 camelCase。 */
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DispatchRecord(
            Long id,
            String tenantId,
            Long fileId,
            Long pipelineInstanceId,
            String channelCode,
            String dispatchTarget,
            String dispatchStatus,
            Integer dispatchAttempt,
            String receiptCode,
            String receiptStatus,
            String externalRequestId,
            String errorCode,
            String errorMessage,
            Instant dispatchedAt,
            Instant ackAt,
            Instant createdAt,
            Instant updatedAt) {
        /** 回显分发错误信息长度上限，与 file_dispatch_record.error_message VARCHAR(1024)（V6）一致。 */
        private static final int ERROR_MESSAGE_MAX_LENGTH = 1024;

        public DispatchRecord {
            dispatchTarget = SensitiveEvidenceMasking.maskText(dispatchTarget);
            errorMessage = SwallowedExceptionLogger.safeMessage(errorMessage, ERROR_MESSAGE_MAX_LENGTH);
        }
    }

    /** 结果版本沿用既有 camelCase 键，未生成的版本字段保留 null。 */
    @Builder
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ResultVersion(
            Long id,
            String tenantId,
            String businessKey,
            Integer versionNo,
            Long jobInstanceId,
            String status,
            Instant effectiveAt,
            Instant deactivatedAt,
            String payloadStorage,
            String payloadRef,
            Instant generatedAt,
            String generatedBy,
            String promotionPolicy,
            String dqGateStatus) {}
}
