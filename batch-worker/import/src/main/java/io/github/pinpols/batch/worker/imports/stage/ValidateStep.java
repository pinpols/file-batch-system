package io.github.pinpols.batch.worker.imports.stage;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.FileStatus;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.core.support.StageProgress;
import io.github.pinpols.batch.worker.imports.config.ImportWorkerConfiguration;
import io.github.pinpols.batch.worker.imports.domain.ImportJobContext;
import io.github.pinpols.batch.worker.imports.domain.ImportStage;
import io.github.pinpols.batch.worker.imports.domain.ImportStageResult;
import io.github.pinpols.batch.worker.imports.domain.ImportValidationErrorCode;
import io.github.pinpols.batch.worker.imports.infrastructure.ImportDataQualityService;
import io.github.pinpols.batch.worker.imports.infrastructure.ImportRecordGovernanceService;
import io.github.pinpols.batch.worker.imports.infrastructure.ImportRecordGovernanceService.BadRecordCommand;
import io.github.pinpols.batch.worker.imports.infrastructure.quality.ControlTotalEvaluator;
import io.github.pinpols.batch.worker.imports.infrastructure.quality.DatasetRuleEvaluator;
import io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationIssue;
import io.github.pinpols.batch.worker.imports.infrastructure.quality.ValidationSession;
import io.github.pinpols.batch.worker.imports.stage.support.ImportStageSupport;

/**
 * Import pipeline 的 VALIDATE 阶段：流式读取 {@code PARSED_RECORDS_PATH} 暂存文件， 对每条记录执行数据质量校验，将通过校验的记录写入
 * {@code VALIDATED_RECORDS_PATH} 暂存文件。
 *
 * <p><b>校验流程</b>：
 *
 * <ol>
 *   <li>数据集级别校验（行数、checksum、schema 字段）——任意失败且不可跳过则立即返回。
 *   <li>逐行按 {@code chunk_size}（默认取 {@link ImportWorkerConfiguration#chunkSize()}）分块校验，
 *       通过的记录写入输出文件，失败记录交 {@link ImportRecordGovernanceService} 处理。
 *   <li>超过跳过阈值时删除输出文件并返回 {@code IMPORT_SKIP_THRESHOLD_EXCEEDED}。
 * </ol>
 *
 * <p>校验完成后更新 {@code file_record} 状态为 {@code VALIDATED} 并写入统计元数据。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ValidateStep implements ImportStageStep {

    // ── duplicate literal constants ─────────────────────────────────────────
    private static final String ERR_SKIP_THRESHOLD_EXCEEDED = "IMPORT_SKIP_THRESHOLD_EXCEEDED";
    private static final String MSG_SKIP_THRESHOLD_EXCEEDED = "skip threshold exceeded";
    private static final String I18N_SKIP_THRESHOLD_EXCEEDED = "error.import.skip_threshold_exceeded";

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final PlatformFileRecordRepository fileRecords;
    private final ImportRecordGovernanceService recordGovernanceService;
    private final ImportDataQualityService dataQualityService;
    private final ImportWorkerConfiguration workerConfiguration;
    private final ControlTotalEvaluator controlTotalEvaluator;
    private final ObjectMapper objectMapper;

    @Override
    public ImportStage stage() {
        return ImportStage.VALIDATE;
    }

    @Override
    public ImportStageResult execute(ImportJobContext context) {
        String parsedRecordsPath =
                ImportStageSupport.stringValue(context.getAttributes().get(PipelineRuntimeKeys.PARSED_RECORDS_PATH));
        if (!EmptyValues.hasText(parsedRecordsPath)) {
            return ImportStageResult.failure(
                    stage(),
                    ImportValidationErrorCode.NO_STREAM.code(),
                    "error.import.validate.no_stream",
                    new Object[] {"parsed records path missing"},
                    "parsed records path missing",
                    objectMapper);
        }
        Path parsedRecordsFile = Path.of(parsedRecordsPath);
        return executeStreaming(context, parsedRecordsFile);
    }

    private ImportStageResult executeStreaming(ImportJobContext context, Path parsedRecordsPath) {
        if (!Files.exists(parsedRecordsPath)) {
            return ImportStageResult.failure(
                    stage(),
                    ImportValidationErrorCode.NO_STREAM.code(),
                    "error.import.validate.no_stream",
                    new Object[] {"parsed records file missing"},
                    "parsed records file missing",
                    objectMapper);
        }
        Path validatedRecordsPath = null;
        ImportStageResult result;
        try {
            ValidationSession session = openValidationSession(context);
            // R-4.3: processDatasetIssues 不需要文件，单独处理不传 path
            ImportStageResult datasetResult = processDatasetIssues(context, session);
            if (datasetResult != null) {
                return datasetResult;
            }
            validatedRecordsPath = ImportStageSupport.createValidatedFile(context);
            // R-4.3: processValidationBatch 内部的 writer 在 try-with-resources 里；
            // 失败标记只记到 StreamingValidationResult，不在 writer 还开着时 delete 文件
            // （旧实现 failStreaming 直接 delete 会导致 writer 还在写的 fd 被 unlink，
            //  Linux 下数据静默丢失、Windows 下直接报错）。
            StreamingValidationResult streamResult =
                    processValidationBatch(context, session, parsedRecordsPath, validatedRecordsPath);
            if (streamResult.failure() != null) {
                // writer 此时已随 processValidationBatch 的 try-with-resources 关闭，安全 delete
                ImportStageSupport.deleteQuietly(validatedRecordsPath);
                return streamResult.failure();
            }
            // ADR-041 Phase1.2:全量记录累加完毕,控制金额对账(声明总额 vs 实际累加和)。
            ImportStageResult controlTotalFailure = processControlTotal(context, session, validatedRecordsPath);
            if (controlTotalFailure != null) {
                return controlTotalFailure;
            }
            writeValidationResult(
                    context,
                    session,
                    validatedRecordsPath,
                    streamResult.validatedCount(),
                    streamResult.loadedCandidateCount());
            if (!recordGovernanceService.withinThreshold(context)) {
                recordGovernanceService.markThresholdExceeded(context);
                ImportStageSupport.deleteQuietly(validatedRecordsPath);
                return ImportStageResult.failure(
                        stage(),
                        ERR_SKIP_THRESHOLD_EXCEEDED,
                        I18N_SKIP_THRESHOLD_EXCEEDED,
                        new Object[0],
                        MSG_SKIP_THRESHOLD_EXCEEDED,
                        objectMapper);
            }
            result = ImportStageResult.success(stage());
            return result;
        } catch (Exception exception) {
            if (validatedRecordsPath != null) {
                ImportStageSupport.deleteQuietly(validatedRecordsPath);
            }
            log.error(
                    "validate stage failed: tenantId={}, fileId={}, message={}",
                    context.getTenantId(),
                    context.getAttributes().get(PipelineRuntimeKeys.FILE_ID),
                    SwallowedExceptionLogger.summary(exception),
                    exception);
            ImportStage failureStage = stage();
            String failureCode = ImportValidationErrorCode.FAILED.code();
            String localizedMessageArgument = exception.getMessage();
            String fallbackMessage = exception.getMessage();
            return ImportStageResult.failure(
                    failureStage,
                    failureCode,
                    "error.import.validate.failed",
                    new Object[] {localizedMessageArgument},
                    fallbackMessage,
                    objectMapper);
        }
    }

    private ValidationSession openValidationSession(ImportJobContext context) {
        List<String> schemaFields = stringList(context.getAttributes().get(PipelineRuntimeKeys.IMPORT_SCHEMA_FIELDS));
        long totalCount =
                ImportStageSupport.numberValue(context.getAttributes().get(PipelineRuntimeKeys.IMPORT_TOTAL_COUNT));
        injectManifestExpectedCount(context);
        ValidationSession session = dataQualityService.beginValidation(context, totalCount, schemaFields);
        dataQualityService.validateDataset(session);
        return session;
    }

    /**
     * ADR-040:把 file_record.metadata_json 里 sidecar(.chk manifest)声明的 expectedRecordCount 写入 context
     * 属性,供 {@link DatasetRuleEvaluator} 在行数校验时对账"声明行数 vs 实际累加行数"。
     *
     * <p>此前 scanner 只写 metadata.expectedRecordCount 无人消费;此处补上读取-对账闭环。读取失败/缺失 时静默跳过(不影响主校验,只是少了
     * manifest 对账)。
     */
    private void injectManifestExpectedCount(ImportJobContext context) {
        String fileIdRaw = context.getFileId();
        if (!EmptyValues.hasText(fileIdRaw)) {
            return;
        }
        try {
            String tenantId = context.getTenantId();
            String normalizedFileId = fileIdRaw.trim();
            Long fileId = Long.valueOf(normalizedFileId);
            Map<String, Object> fileRecord = fileRecords.loadFileRecord(tenantId, fileId);
            Object metadataJson = fileRecord == null ? null : fileRecord.get("metadata_json");
            if (metadataJson == null) {
                return;
            }
            String metadataText = String.valueOf(metadataJson);
            Map<String, Object> metadata = objectMapper.readValue(metadataText, MAP_TYPE);
            Object expected = metadata.get(DatasetRuleEvaluator.ATTR_EXPECTED_RECORD_COUNT);
            if (expected != null) {
                context.getAttributes().put(DatasetRuleEvaluator.ATTR_EXPECTED_RECORD_COUNT, expected);
            }
        } catch (NumberFormatException | JsonProcessingException e) {
            log.warn(
                    "Failed to read manifest expectedRecordCount; skipping record-count reconciliation: tenantId={} fileId={} cause={}",
                    context.getTenantId(),
                    fileIdRaw,
                    SwallowedExceptionLogger.summary(e));
        }
    }

    private ImportStageResult processDatasetIssues(ImportJobContext context, ValidationSession session) {
        // R-4.3: 数据集级校验阶段 validatedRecordsPath 尚未创建，
        // 超阈值直接返回失败结果即可，不需要 delete（之前代码传 null 进来也是 no-op）。
        for (ValidationIssue issue : session.datasetIssues()) {
            ValidationErrorOutcome outcome = recordValidationError(
                    context,
                    issue.recordNo() == null ? 0L : issue.recordNo(),
                    issue.errorCode(),
                    issue.errorMessage(),
                    issue.rawRecord());
            if (outcome.stop()) {
                return ImportStageResult.failure(
                        stage(),
                        outcome.errorCode(),
                        "error.import.validate.row_invalid",
                        new Object[] {outcome.errorMessage()},
                        outcome.errorMessage(),
                        objectMapper);
            }
            if (!recordGovernanceService.withinThreshold(context)) {
                recordGovernanceService.markThresholdExceeded(context);
                return ImportStageResult.failure(
                        stage(),
                        ERR_SKIP_THRESHOLD_EXCEEDED,
                        I18N_SKIP_THRESHOLD_EXCEEDED,
                        new Object[0],
                        MSG_SKIP_THRESHOLD_EXCEEDED,
                        objectMapper);
            }
        }
        return null;
    }

    /**
     * ADR-041 Phase1.2:启用控制金额对账后，缺少核对依据或声明总额与累加和超出容差均记失败记录，并以
     * IMPORT_VALIDATE_CONTROL_TOTAL 阻断阶段。
     */
    private ImportStageResult processControlTotal(
            ImportJobContext context, ValidationSession session, Path validatedRecordsPath) {
        ValidationIssue issue = controlTotalEvaluator.finalizeCheck(session);
        if (issue == null) {
            return null;
        }
        ValidationErrorOutcome outcome =
                recordValidationError(context, 0L, issue.errorCode(), issue.errorMessage(), null);
        if (outcome.stop()) {
            ImportStageSupport.deleteQuietly(validatedRecordsPath);
            return ImportStageResult.failure(
                    stage(),
                    outcome.errorCode(),
                    "error.import.validate.row_invalid",
                    new Object[] {outcome.errorMessage()},
                    outcome.errorMessage(),
                    objectMapper);
        }
        return null;
    }

    private StreamingValidationResult processValidationBatch(
            ImportJobContext context, ValidationSession session, Path parsedRecordsPath, Path validatedRecordsPath)
            throws IOException {
        int chunkSize = resolveChunkSize(context);
        try (BufferedReader reader = Files.newBufferedReader(parsedRecordsPath, StandardCharsets.UTF_8);
                BufferedWriter writer = Files.newBufferedWriter(
                        validatedRecordsPath,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            return validateStreamingRecords(context, session, reader, writer, chunkSize);
        }
    }

    private StreamingValidationResult validateStreamingRecords(
            ImportJobContext context,
            ValidationSession session,
            BufferedReader reader,
            BufferedWriter writer,
            int chunkSize)
            throws IOException {
        long recordNo = 0L;
        long validatedCount = 0L;
        long loadedCandidateCount = 0L;
        List<Map<String, Object>> chunk = new ArrayList<>(chunkSize);
        long chunkStartRecordNo = 1L;
        String line;
        while ((line = reader.readLine()) != null) {
            if (!EmptyValues.hasText(line)) {
                continue;
            }
            recordNo++;
            Map<String, Object> row;
            try {
                row = objectMapper.readValue(line, MAP_TYPE);
            } catch (Exception exception) {
                SwallowedExceptionLogger.warn(ValidateStep.class, "catch:Exception", exception);

                ImportStageResult failureResult = handleUnparsableLine(context, recordNo, line, exception);
                if (failureResult != null) {
                    return new StreamingValidationResult(validatedCount, loadedCandidateCount, failureResult);
                }
                continue;
            }
            if (chunk.isEmpty()) {
                chunkStartRecordNo = recordNo;
            }
            chunk.add(row);
            if (chunk.size() >= chunkSize) {
                ChunkProcessResult result = processChunk(context, session, chunk, chunkStartRecordNo, writer);
                validatedCount += result.validCount();
                loadedCandidateCount += result.validCount();
                StageProgress.report(context, validatedCount, null, null);
                if (!result.success()) {
                    ImportStageResult failureResult = chunkFailure(result);
                    return new StreamingValidationResult(validatedCount, loadedCandidateCount, failureResult);
                }
                chunk.clear();
            }
        }
        if (!chunk.isEmpty()) {
            ChunkProcessResult result = processChunk(context, session, chunk, chunkStartRecordNo, writer);
            validatedCount += result.validCount();
            loadedCandidateCount += result.validCount();
            if (!result.success()) {
                ImportStageResult failureResult = chunkFailure(result);
                return new StreamingValidationResult(validatedCount, loadedCandidateCount, failureResult);
            }
        }
        return new StreamingValidationResult(validatedCount, loadedCandidateCount, null);
    }

    /** 行无法反序列化时登记坏行；返回非空表示需终止整个阶段，返回 null 表示跳过该行继续。 */
    private ImportStageResult handleUnparsableLine(
            ImportJobContext context, long recordNo, String line, Exception exception) {
        ValidationErrorOutcome outcome = recordValidationError(
                context, recordNo, ImportValidationErrorCode.TYPE_INVALID.code(), exception.getMessage(), line);
        if (outcome.stop()) {
            return ImportStageResult.failure(
                    stage(),
                    outcome.errorCode(),
                    "error.import.validate.row_invalid",
                    new Object[] {outcome.errorMessage()},
                    outcome.errorMessage(),
                    objectMapper);
        }
        if (!recordGovernanceService.withinThreshold(context)) {
            recordGovernanceService.markThresholdExceeded(context);
            return ImportStageResult.failure(stage(), ERR_SKIP_THRESHOLD_EXCEEDED, MSG_SKIP_THRESHOLD_EXCEEDED);
        }
        return null;
    }

    private ImportStageResult chunkFailure(ChunkProcessResult result) {
        return ImportStageResult.failure(
                stage(),
                result.errorCode(),
                "error.import.validate.row_invalid",
                new Object[] {result.errorMessage()},
                result.errorMessage(),
                objectMapper);
    }

    private void writeValidationResult(
            ImportJobContext context,
            ValidationSession session,
            Path validatedRecordsPath,
            long validatedCount,
            long loadedCandidateCount) {
        context.getAttributes().put(PipelineRuntimeKeys.VALIDATED_RECORDS_PATH, validatedRecordsPath.toString());
        context.getAttributes().put(PipelineRuntimeKeys.IMPORT_VALIDATED_COUNT, validatedCount);
        context.getAttributes().put("qualityChecks", session.appliedChecks());
        context.getAttributes().put(PipelineRuntimeKeys.IMPORT_CUSTOMER_PAYLOAD_COUNT, loadedCandidateCount);
        String validatedStatus = FileStatus.VALIDATED.code();
        long skippedCount =
                ImportStageSupport.numberValue(context.getAttributes().get(PipelineRuntimeKeys.IMPORT_SKIPPED_COUNT));
        long badRecordCount = badRecordCount(context);
        boolean manualReviewRequired =
                Boolean.TRUE.equals(context.getAttributes().get(ImportRuntimeKeys.MANUAL_REVIEW_REQUIRED));
        Map<String, Object> validationMetadata = Map.of(
                PipelineRuntimeKeys.IMPORT_VALIDATED_COUNT,
                validatedCount,
                PipelineRuntimeKeys.IMPORT_SKIPPED_COUNT,
                skippedCount,
                "badRecordCount",
                badRecordCount,
                ImportRuntimeKeys.MANUAL_REVIEW_REQUIRED,
                manualReviewRequired,
                "qualityChecks",
                session.appliedChecks(),
                PipelineRuntimeKeys.VALIDATED_RECORDS_PATH,
                validatedRecordsPath.toString());
        ImportStageSupport.updateFileStatusRecoverAware(fileRecords, context, validatedStatus, validationMetadata);
    }

    private record StreamingValidationResult(
            long validatedCount, long loadedCandidateCount, ImportStageResult failure) {}

    private ChunkProcessResult processChunk(
            ImportJobContext context,
            ValidationSession session,
            List<Map<String, Object>> chunk,
            long chunkStartRecordNo,
            BufferedWriter writer)
            throws IOException {
        // ADR-041 Phase1.2:控制金额对账按到达的全量记录累加(含将被判无效的行——trailer 声明的是上游发出的总额,
        // 对账「数对不对/全不全」,在 finalize 比对前于每 chunk 累加)。
        controlTotalEvaluator.accumulate(session, chunk);
        Map<Long, ValidationIssue> issues = dataQualityService.validateChunkRows(session, chunk, chunkStartRecordNo);
        long validCount = 0L;
        for (int index = 0; index < chunk.size(); index++) {
            long recordNo = chunkStartRecordNo + index;
            ValidationIssue issue = issues.get(recordNo);
            if (issue != null) {
                ValidationErrorOutcome outcome = recordValidationError(
                        context, recordNo, issue.errorCode(), issue.errorMessage(), issue.rawRecord());
                if (outcome.stop()) {
                    return ChunkProcessResult.failure(outcome.errorCode(), outcome.errorMessage(), validCount);
                }
                if (!recordGovernanceService.withinThreshold(context)) {
                    recordGovernanceService.markThresholdExceeded(context);
                    return ChunkProcessResult.failure(
                            ERR_SKIP_THRESHOLD_EXCEEDED, MSG_SKIP_THRESHOLD_EXCEEDED, validCount);
                }
                continue;
            }
            Map<String, Object> validRecord = chunk.get(index);
            String serializedRecord = objectMapper.writeValueAsString(validRecord);
            writer.write(serializedRecord);
            writer.newLine();
            validCount++;
        }
        return ChunkProcessResult.success(validCount);
    }

    /**
     * P1: 改为返回 {@link ValidationErrorOutcome},不再用 IllegalStateException 控流。 调用方根据 shouldStop()
     * 决定是否提前返回 ChunkProcessResult.failure(...)。
     *
     * <p>旧实现 throw → processValidationBatch 外层 catch(Exception) → 抹成 IMPORT_VALIDATE_FAILED 失败码,丢失了
     * "skip threshold exceeded" / "FAIL_BATCH" 语义。
     */
    private ValidationErrorOutcome recordValidationError(
            ImportJobContext context, long recordNo, String errorCode, String errorMessage, Object rawRecord) {
        boolean validationErrorMustBeRecordedAsFailure =
                isReconciliationGate(errorCode) || !recordGovernanceService.isSkippable(errorCode);
        if (validationErrorMustBeRecordedAsFailure) {
            BadRecordCommand command = BadRecordCommand.builder()
                    .stage(stage())
                    .recordNo(recordNo)
                    .errorCode(errorCode)
                    .errorMessage(errorMessage)
                    .rawRecord(rawRecord)
                    .build();
            recordGovernanceService.recordFailedRecord(context, command);
            return ValidationErrorOutcome.stop(errorCode, errorMessage);
        }
        BadRecordCommand command = BadRecordCommand.builder()
                .stage(stage())
                .recordNo(recordNo)
                .errorCode(errorCode)
                .errorMessage(errorMessage)
                .rawRecord(rawRecord)
                .build();
        recordGovernanceService.recordSkippedRecord(context, command);
        if (recordGovernanceService.shouldFailOnSkip(errorCode)) {
            return ValidationErrorOutcome.stop(errorCode, "skip action FAIL_BATCH");
        }
        return ValidationErrorOutcome.CONTINUE;
    }

    private boolean isReconciliationGate(String errorCode) {
        return ImportValidationErrorCode.CONTROL_RECORD.code().equals(errorCode)
                || ImportValidationErrorCode.CONTROL_TOTAL.code().equals(errorCode)
                || ImportValidationErrorCode.ROW_COUNT.code().equals(errorCode);
    }

    /** P1: 校验错误处置结果,替代原 IllegalStateException 控流。 */
    private record ValidationErrorOutcome(boolean stop, String errorCode, String errorMessage) {
        static final ValidationErrorOutcome CONTINUE = new ValidationErrorOutcome(false, null, null);

        static ValidationErrorOutcome stop(String errorCode, String errorMessage) {
            return new ValidationErrorOutcome(true, errorCode, errorMessage);
        }
    }

    private long badRecordCount(ImportJobContext context) {
        Object value = context.getAttributes().get("badRecords");
        if (value instanceof List<?> list) {
            return list.size();
        }
        return 0L;
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item != null && EmptyValues.hasText(String.valueOf(item))) {
                    result.add(String.valueOf(item));
                }
            }
            return result;
        }
        return List.of();
    }

    private int resolveChunkSize(ImportJobContext context) {
        return ImportStageSupport.resolveChunkSize(context, workerConfiguration);
    }

    private record ChunkProcessResult(boolean success, String errorCode, String errorMessage, long validCount) {
        static ChunkProcessResult success(long validCount) {
            return new ChunkProcessResult(true, null, null, validCount);
        }

        static ChunkProcessResult failure(String errorCode, String errorMessage, long validCount) {
            return new ChunkProcessResult(false, errorCode, errorMessage, validCount);
        }
    }
}
