package io.github.pinpols.batch.console.domain.file.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import lombok.Builder;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.enums.FileTemplateType;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.application.contract.response.file.ConsolePresignDownloadResponse;
import io.github.pinpols.batch.console.domain.file.application.ConsoleFileApplicationService;
import io.github.pinpols.batch.console.domain.file.application.contract.request.ArchiveFileRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.ConsoleFileCompleteChunksRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.ConsoleFileUploadBindingRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.DeleteFileRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.FileArrivalGroupActionRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.PresignDownloadFileRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.request.RedispatchFileRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunkUploadResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunksStatusResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileOperationResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFilePresignUploadResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileUploadTargetResponse;
import io.github.pinpols.batch.console.domain.file.mapper.FileRecordMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FileTemplateConfigMapper;
import io.github.pinpols.batch.console.domain.file.view.FileRecordStorageView;
import io.github.pinpols.batch.console.domain.file.view.FileTemplateConfigQueryView;
import io.github.pinpols.batch.console.shared.approval.OrchestratorApprovalClient;
import io.github.pinpols.batch.console.shared.approval.OrchestratorApprovalClient.ApprovalSubmitCommand;
import io.github.pinpols.batch.console.shared.approval.OrchestratorApprovalClient.ApprovalTargetBinding;
import io.github.pinpols.batch.console.shared.client.OrchestratorInternalRestClient;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * 文件治理 BFF：把 console 的文件操作 HTTP 请求转发到 orchestrator {@code /internal/files/**}，承担自由文本清洗与审批门控。
 *
 * <p>操作集：{@code archive / delete / redispatch / presignDownload / operateArrivalGroup /
 * presignUpload / confirmArrival}。其中：
 *
 * <ul>
 *   <li><b>presignDownload 两阶段</b>：请求未带 {@code approvalId} 时先发审批（返回 approvalNo，前端保存后再调）； 带 {@code
 *       approvalId} 时先 {@link #requireApprovedApproval} 校验审批已通过或已执行，再拿 presign URL。 与 {@link
 *       DefaultConsoleFileGovernanceService} 里加密文件走 console 代理 URL 的逻辑配合， 保证敏感文件下载全程有审批留痕。
 *   <li><b>请求三件套</b>：所有下游调用都带 {@code Idempotency-Key / X-Request-Id / X-Trace-Id} （与 {@link
 *       Job 操作端口协议一致）。
 *   <li><b>文本入参清洗</b>：channelCode / reason / operatorId 经 {@link ConsoleTextSanitizer#safeInput}
 *       截断并过滤控制字符再落到下游。
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class DefaultConsoleFileApplicationService implements ConsoleFileApplicationService {

    /**
     * 转发给 orchestrator 文件操作的操作人 ID 长度上限，
     * 与控制台请求侧操作人 ID 的 @Size(max = 64) 口径一致；
     * 落库列 file_audit_log.operator_id 已在 V349__file_audit_log_operator_id_widen.sql 放宽到 VARCHAR(128)。
     */
    private static final int OPERATOR_ID_MAX_LENGTH = 64;

    /**
     * 文件操作原因，
     * 与 DeleteFileRequest / ArchiveFileRequest / RedispatchFileRequest / PresignDownloadFileRequest.reason 的 @Size(max = 512) 一致。
     */
    private static final int REASON_MAX_LENGTH = 512;

    /**
     * 文件渠道编码，对应 file_channel_config.channel_code VARCHAR(128)（V6__create_file_tables.sql）
     * ，与 RedispatchFileRequest.channelCode 的 @Size(max = 128) 一致。
     */
    private static final int CHANNEL_CODE_MAX_LENGTH = 128;

    /**
     * 预签名上传的文件名长度上限，取常见文件系统单个文件名上限 255；
     * file_record.file_name 为 VARCHAR(512)（V6__create_file_tables.sql）。
     */
    private static final int UPLOAD_FILE_NAME_MAX_LENGTH = 255;

    private final OrchestratorInternalRestClient orchestratorInternalRestClient;
    private final OrchestratorApprovalClient approvalClient;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;
    // P0-2 (ADR audit 2026-05-14): 所有租户参数走 guard 解析，禁止信任 body/query 中的 tenantId；
    // 非全局角色账号若 body tenantId 与 JWT 不一致直接 FORBIDDEN，跨租户操作被拦截。
    private final TenantIdResolver tenantGuard;
    private final FileRecordMapper fileRecordMapper;
    private final FileTemplateConfigMapper fileTemplateConfigMapper;
    private final BatchObjectStore objectStore;
    private final S3StorageProperties s3StorageProperties;

    @Override
    public ConsoleFileOperationResponse archive(ArchiveFileRequest request, String idempotencyKey) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        FileExecContext ctx = FileExecContext.builder()
                .tenantId(tenantId)
                .fileId(request.getFileId())
                .reason(request.getReason())
                .idempotencyKey(idempotencyKey)
                .operation("archive")
                .build();
        return executeFileOperation(ctx);
    }

    @Override
    public ConsoleFileOperationResponse delete(DeleteFileRequest request, String idempotencyKey) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        FileExecContext ctx = FileExecContext.builder()
                .tenantId(tenantId)
                .fileId(request.getFileId())
                .reason(request.getReason())
                .idempotencyKey(idempotencyKey)
                .operation("delete")
                .build();
        return executeFileOperation(ctx);
    }

    @Override
    public ConsoleFileOperationResponse redispatch(RedispatchFileRequest request, String idempotencyKey) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        FileExecContext ctx = FileExecContext.builder()
                .tenantId(tenantId)
                .fileId(request.getFileId())
                .channelCode(request.getChannelCode())
                .reason(request.getReason())
                .idempotencyKey(idempotencyKey)
                .operation("redispatch")
                .build();
        return executeFileOperation(ctx);
    }

    @Override
    public ConsolePresignDownloadResponse presignDownload(PresignDownloadFileRequest request, String idempotencyKey) {
        if (request.getApprovalId() == null || request.getApprovalId().isBlank()) {
            ApprovalSubmitContext approvalCtx = ApprovalSubmitContext.builder()
                    .approvalType("DOWNLOAD")
                    .actionType("DOWNLOAD")
                    .targetType("FILE")
                    .targetId(String.valueOf(request.getFileId()))
                    .payload(request)
                    .approvalReason(request.getReason())
                    .idempotencyKey(idempotencyKey)
                    .build();
            return submitApproval(approvalCtx);
        }
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        // 审批二次校验绑定到本次下载的 fileId（targetType=FILE），与提交侧写入的 targetId 对称，
        // 消灭"任一已 APPROVED 的下载审批单解锁任意加密文件"的同租越权（此前 File 版漏了该绑定）。
        approvalClient.requireApprovedApproval(
                tenantId, request.getApprovalId(), ApprovalTargetBinding.file(request.getFileId()));
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        RestClient restClient = orchestratorInternalRestClient.client();
        String operatorId = ConsoleTextSanitizer.safeInput(requestMetadata.operatorId(), OPERATOR_ID_MAX_LENGTH);
        String traceId = requestMetadata.traceId();
        String reason = ConsoleTextSanitizer.safeInput(request.getReason(), REASON_MAX_LENGTH);
        String approvalId = request.getApprovalId();
        FileOperationRequest fileOperation =
                new FileOperationRequest(tenantId, null, operatorId, traceId, reason, approvalId);
        FileDownloadResponse response = restClient
                .post()
                .uri("/internal/files/{fileId}/presign", request.getFileId())
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .header(CommonConstants.DEFAULT_REQUEST_ID_HEADER, requestMetadata.requestId())
                .header(CommonConstants.DEFAULT_TRACE_ID_HEADER, requestMetadata.traceId())
                .body(fileOperation)
                .retrieve()
                .body(FileDownloadResponse.class);
        return response == null ? null : new ConsolePresignDownloadResponse(null, response.downloadUrl());
    }

    @Override
    public ConsoleFileOperationResponse operateArrivalGroup(
            FileArrivalGroupActionRequest request, String idempotencyKey) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        RestClient restClient = orchestratorInternalRestClient.client();
        String action = request.getAction();
        String operatorId = ConsoleTextSanitizer.safeInput(requestMetadata.operatorId(), OPERATOR_ID_MAX_LENGTH);
        String traceId = requestMetadata.traceId();
        String reason = ConsoleTextSanitizer.safeInput(request.getReason(), REASON_MAX_LENGTH);
        Long extendWaitSeconds = request.getExtendWaitSeconds();
        ArrivalGroupOperationRequest arrivalGroupOperation =
                new ArrivalGroupOperationRequest(tenantId, action, operatorId, traceId, reason, extendWaitSeconds);
        FileOperationResponse response = restClient
                .post()
                .uri("/internal/files/arrival-groups/{fileGroupCode}/actions", request.getFileGroupCode())
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .header(CommonConstants.DEFAULT_REQUEST_ID_HEADER, requestMetadata.requestId())
                .header(CommonConstants.DEFAULT_TRACE_ID_HEADER, requestMetadata.traceId())
                .body(arrivalGroupOperation)
                .retrieve()
                .body(FileOperationResponse.class);
        return response == null ? null : new ConsoleFileOperationResponse(response.status());
    }

    @Override
    public ConsoleFilePresignUploadResponse presignUpload(
            String tenantId,
            String channelCode,
            String fileName,
            ConsoleFileUploadBindingRequest binding,
            String idempotencyKey) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        RestClient restClient = orchestratorInternalRestClient.client();
        String safeChannelCode = ConsoleTextSanitizer.safeInput(channelCode, CHANNEL_CODE_MAX_LENGTH);
        String safeFileName = ConsoleTextSanitizer.safeInput(fileName, UPLOAD_FILE_NAME_MAX_LENGTH);
        String operatorId = ConsoleTextSanitizer.safeInput(requestMetadata.operatorId(), OPERATOR_ID_MAX_LENGTH);
        String traceId = requestMetadata.traceId();
        if (binding != null) {
            FileTemplateConfigQueryView template = fileTemplateConfigMapper.selectEnabledByTenantAndCode(
                    resolvedTenantId, binding.bundleTemplateCode());
            if (template == null
                    || !Boolean.TRUE.equals(template.enabled())
                    || !FileTemplateType.IMPORT.code().equals(template.templateType())) {
                throw BizException.of(
                        ResultCode.INVALID_ARGUMENT,
                        ResultCode.INVALID_ARGUMENT.detailKey(),
                        "manual upload template must be enabled for the selected tenant");
            }
        }
        PresignUploadRequest body = new PresignUploadRequest(
                resolvedTenantId,
                safeChannelCode,
                safeFileName,
                operatorId,
                traceId,
                binding == null ? null : binding.calendarCode(),
                binding == null ? null : binding.workflowDefinitionId(),
                binding == null ? null : binding.fileGroupCode(),
                binding == null ? null : binding.bizDate(),
                binding == null ? null : binding.requiredFileNames(),
                binding == null ? null : binding.bundleTemplateCode());
        return restClient
                .post()
                .uri("/internal/files/presign-upload")
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, idempotencyKey)
                .header(CommonConstants.DEFAULT_REQUEST_ID_HEADER, requestMetadata.requestId())
                .header(CommonConstants.DEFAULT_TRACE_ID_HEADER, requestMetadata.traceId())
                .body(body)
                .retrieve()
                .body(ConsoleFilePresignUploadResponse.class);
    }

    @Override
    public List<ConsoleFileUploadTargetResponse> listManualUploadTargets(String tenantId) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        List<ConsoleFileUploadTargetResponse> targets = orchestratorInternalRestClient
                .client()
                .get()
                .uri("/internal/file-group-expectations/upload-targets?tenantId={tenantId}", resolvedTenantId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return targets == null ? List.of() : targets;
    }

    private record PresignUploadRequest(
            String tenantId,
            String channelCode,
            String fileName,
            String operatorId,
            String traceId,
            String calendarCode,
            Long workflowDefinitionId,
            String fileGroupCode,
            LocalDate bizDate,
            List<String> requiredFileNames,
            String bundleTemplateCode) {}

    @Override
    public ConsoleFileOperationResponse uploadContent(
            String tenantId, Long fileId, MultipartFile file, String idempotencyKey) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        if (file == null || file.isEmpty()) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.file.content_required");
        }
        FileRecordStorageView fileRecord = requireObjectStoreFileRecord(resolvedTenantId, fileId);
        return uploadStoredContent(fileRecord, file);
    }

    @Override
    public ConsoleFileChunksStatusResponse listUploadedChunks(String tenantId, Long fileId) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        FileRecordStorageView fileRecord = requireObjectStoreFileRecord(resolvedTenantId, fileId);
        ConsoleFileChunkUploadSupport.ChunkStorageTarget target = new ConsoleFileChunkUploadSupport.ChunkStorageTarget(
                objectStore, resolveBucket(fileRecord), resolvedTenantId, fileId);
        return ConsoleFileChunkUploadSupport.listUploadedChunks(target);
    }

    @Override
    public ConsoleFileChunkUploadResponse uploadChunk(
            String tenantId, Long fileId, int chunkIndex, int totalChunks, MultipartFile chunk) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        FileRecordStorageView fileRecord = requireObjectStoreFileRecord(resolvedTenantId, fileId);
        ConsoleFileChunkUploadSupport.ChunkStorageTarget target = new ConsoleFileChunkUploadSupport.ChunkStorageTarget(
                objectStore, resolveBucket(fileRecord), resolvedTenantId, fileId);
        return ConsoleFileChunkUploadSupport.uploadChunk(target, chunkIndex, totalChunks, chunk);
    }

    @Override
    public ConsoleFileOperationResponse completeChunks(
            String tenantId, Long fileId, ConsoleFileCompleteChunksRequest request) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        if (request == null || request.totalChunks() == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.file.content_required");
        }
        FileRecordStorageView fileRecord = requireObjectStoreFileRecord(resolvedTenantId, fileId);
        ConsoleFileChunkUploadSupport.ChunkStorageTarget target = new ConsoleFileChunkUploadSupport.ChunkStorageTarget(
                objectStore, resolveBucket(fileRecord), resolvedTenantId, fileId);
        String contentType = EmptyValues.hasText(request.contentType()) ? request.contentType() : fileRecord.mimeType();
        return ConsoleFileChunkUploadSupport.completeChunks(
                target, fileRecord.storagePath(), request.totalChunks(), contentType);
    }

    private FileRecordStorageView requireObjectStoreFileRecord(String resolvedTenantId, Long fileId) {
        if (fileId == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.file.id_required");
        }
        FileRecordStorageView fileRecord = fileRecordMapper.selectFileRecordById(resolvedTenantId, fileId);
        if (fileRecord == null) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.file.record_not_found");
        }
        if ("LOCAL".equalsIgnoreCase(fileRecord.storageType())) {
            throw BizException.of(
                    ResultCode.STATE_CONFLICT,
                    ResultCode.STATE_CONFLICT.detailKey(),
                    "content upload requires object-store backed file record");
        }
        if (!EmptyValues.hasText(fileRecord.storagePath())) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.file.storage_path_missing");
        }
        return fileRecord;
    }

    private String resolveBucket(FileRecordStorageView fileRecord) {
        return EmptyValues.hasText(fileRecord.storageBucket())
                ? fileRecord.storageBucket()
                : s3StorageProperties.getBucket();
    }

    private ConsoleFileOperationResponse uploadStoredContent(FileRecordStorageView fileRecord, MultipartFile file) {
        String bucket = resolveBucket(fileRecord);
        String contentType = resolveUploadContentType(fileRecord, file);
        try (InputStream inputStream = file.getInputStream()) {
            objectStore.put(bucket, fileRecord.storagePath(), inputStream, file.getSize(), contentType);
            return new ConsoleFileOperationResponse("UPLOADED");
        } catch (IOException exception) {
            throw new IllegalStateException("failed to open upload stream", exception);
        }
    }

    private String resolveUploadContentType(FileRecordStorageView fileRecord, MultipartFile file) {
        String contentType = file.getContentType();
        if (!EmptyValues.hasText(contentType)) {
            contentType = fileRecord.mimeType();
        }
        if (!EmptyValues.hasText(contentType)) {
            contentType = "application/octet-stream";
        }
        return contentType;
    }

    @Override
    public ConsoleFileOperationResponse confirmArrival(String tenantId, Long fileId, String idempotencyKey) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        FileExecContext ctx = FileExecContext.builder()
                .tenantId(resolvedTenantId)
                .fileId(fileId)
                .reason("tenant confirmed arrival")
                .idempotencyKey(idempotencyKey)
                .operation("confirm-arrival")
                .build();
        return executeFileOperation(ctx);
    }

    @Builder
    private record FileExecContext(
            String tenantId,
            Long fileId,
            String channelCode,
            String reason,
            String idempotencyKey,
            String operation,
            String approvalId) {}

    @Builder
    private record ApprovalSubmitContext(
            String approvalType,
            String actionType,
            String targetType,
            String targetId,
            Object payload,
            String approvalReason,
            String idempotencyKey) {}

    private ConsoleFileOperationResponse executeFileOperation(FileExecContext ctx) {
        ConsoleRequestMetadata requestMetadata = requestMetadataResolver.current();
        RestClient restClient = orchestratorInternalRestClient.client();
        String tenantId = ctx.tenantId();
        String sanitizedChannelCode = ConsoleTextSanitizer.safeInput(ctx.channelCode(), CHANNEL_CODE_MAX_LENGTH);
        String sanitizedOperatorId =
                ConsoleTextSanitizer.safeInput(requestMetadata.operatorId(), OPERATOR_ID_MAX_LENGTH);
        String traceId = requestMetadata.traceId();
        String sanitizedReason = ConsoleTextSanitizer.safeInput(ctx.reason(), REASON_MAX_LENGTH);
        String approvalId = ctx.approvalId();
        FileOperationRequest fileOperation = new FileOperationRequest(
                tenantId, sanitizedChannelCode, sanitizedOperatorId, traceId, sanitizedReason, approvalId);
        FileOperationResponse response = restClient
                .post()
                .uri("/internal/files/{fileId}/" + ctx.operation(), ctx.fileId())
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, ctx.idempotencyKey())
                .header(CommonConstants.DEFAULT_REQUEST_ID_HEADER, requestMetadata.requestId())
                .header(CommonConstants.DEFAULT_TRACE_ID_HEADER, requestMetadata.traceId())
                .body(fileOperation)
                .retrieve()
                .body(FileOperationResponse.class);
        return response == null ? null : new ConsoleFileOperationResponse(response.status());
    }

    private ConsolePresignDownloadResponse submitApproval(ApprovalSubmitContext ctx) {
        // P0 (adv-review 2026-07-13)：审批提交必须经 tenantGuard.resolveTenant 校验/覆盖 body 声明的
        // tenantId，与 presignDownload 带 approvalId 分支一致；否则租户 A 会话可借 body tenantId=B
        // 向租户 B 的审批队列注入攻击者可控审批单（跨租户写越权）。
        Object approvalPayload = ctx.payload();
        String requestedTenantId = extractTenantId(approvalPayload);
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        OrchestratorApprovalClient.ApprovalSubmitCommand.ApprovalSubmitCommandBuilder approvalCommandBuilder =
                ApprovalSubmitCommand.builder()
                        .tenantId(tenantId)
                        .approvalType(ctx.approvalType())
                        .actionType(ctx.actionType())
                        .targetType(ctx.targetType())
                        .targetId(ctx.targetId());
        String payloadJson = JsonUtils.toJson(ctx.payload());
        ApprovalSubmitCommand approvalCommand = approvalCommandBuilder
                .payloadJson(payloadJson)
                .approvalReason(ctx.approvalReason())
                .idempotencyKey(ctx.idempotencyKey())
                .build();
        String approvalNo = approvalClient.submitApproval(approvalCommand);
        return new ConsolePresignDownloadResponse(approvalNo, null);
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String extractTenantId(Object payload) {
        if (payload instanceof PresignDownloadFileRequest request) {
            return request.getTenantId();
        }
        if (payload instanceof ArchiveFileRequest request) {
            return request.getTenantId();
        }
        if (payload instanceof DeleteFileRequest request) {
            return request.getTenantId();
        }
        if (payload instanceof RedispatchFileRequest request) {
            return request.getTenantId();
        }
        if (payload instanceof FileArrivalGroupActionRequest request) {
            return request.getTenantId();
        }
        return null;
    }

    private record FileOperationRequest(
            String tenantId, String channelCode, String operatorId, String traceId, String reason, String approvalId) {}

    private record FileOperationResponse(String status) {}

    private record FileDownloadResponse(String downloadUrl) {}

    private record ArrivalGroupOperationRequest(
            String tenantId, String action, String operatorId, String traceId, String reason, Long extendWaitSeconds) {}
}
