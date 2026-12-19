package io.github.pinpols.batch.console.domain.file.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.CommonResponse;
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
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.Idempotent;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 控制台文件治理 REST：归档、删除、重派、预签名下载、到达组操作（需幂等键）。
 *
 * <p>P0-1 角色授权（ADR audit 2026-05-14）：文件治理是高危操作（删除/归档/重派），要求 {@code ROLE_ADMIN}/{@code
 * ROLE_TENANT_ADMIN} 之一；审计角色只读不在此处。
 */
@RestController
@Validated
@RequestMapping("/api/console/files")
@RequiredArgsConstructor
@Idempotent
@PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN)
public class ConsoleFileController {

    private final ConsoleFileApplicationService applicationService;
    private final ConsoleResponseFactory responseFactory;

    /** 归档文件。 */
    @PostMapping("/archive")
    public CommonResponse<ConsoleFileOperationResponse> archive(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody ArchiveFileRequest request) {
        return responseFactory.success(applicationService.archive(request, idempotencyKey));
    }

    /** 删除文件记录（物理删除）。 */
    @DeleteMapping("/{fileId}")
    public CommonResponse<ConsoleFileOperationResponse> delete(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @PathVariable Long fileId,
            @RequestParam("tenantId") String tenantId,
            @RequestParam(required = false) String reason) {
        DeleteFileRequest request = new DeleteFileRequest();
        request.setFileId(fileId);
        request.setTenantId(tenantId);
        request.setReason(reason);
        return responseFactory.success(applicationService.delete(request, idempotencyKey));
    }

    /** 重新派发文件任务。 */
    @PostMapping("/redispatch")
    public CommonResponse<ConsoleFileOperationResponse> redispatch(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody RedispatchFileRequest request) {
        return responseFactory.success(applicationService.redispatch(request, idempotencyKey));
    }

    /** 获取预签名下载地址。 */
    @PostMapping("/presign-download")
    public CommonResponse<ConsolePresignDownloadResponse> presignDownload(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody PresignDownloadFileRequest request) {
        return responseFactory.success(applicationService.presignDownload(request, idempotencyKey));
    }

    /** 对到达组执行批量动作。 */
    @PostMapping("/arrival-groups/action")
    public CommonResponse<ConsoleFileOperationResponse> operateArrivalGroup(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody FileArrivalGroupActionRequest request) {
        return responseFactory.success(applicationService.operateArrivalGroup(request, idempotencyKey));
    }

    /** 获取预签名上传地址（租户主动上传文件）。 */
    @PostMapping("/presign-upload")
    public CommonResponse<ConsoleFilePresignUploadResponse> presignUpload(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @RequestParam("tenantId") String tenantId,
            @RequestParam("channelCode") String channelCode,
            @RequestParam("fileName") String fileName,
            @Valid @RequestBody(required = false) ConsoleFileUploadBindingRequest binding) {
        return responseFactory.success(
                applicationService.presignUpload(tenantId, channelCode, fileName, binding, idempotencyKey));
    }

    /** 返回当前租户已经配置并启用的人工上传目标。 */
    @GetMapping("/manual-upload-targets")
    public CommonResponse<List<ConsoleFileUploadTargetResponse>> listManualUploadTargets(
            @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(applicationService.listManualUploadTargets(tenantId));
    }

    /** 上传文件内容。S3 与本地文件系统都经 BatchObjectStore 写入，不暴露真实存储路径。 */
    @PutMapping("/{fileId}/content")
    public CommonResponse<ConsoleFileOperationResponse> uploadContent(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @PathVariable Long fileId,
            @RequestParam("tenantId") String tenantId,
            @RequestParam("file") MultipartFile file) {
        return responseFactory.success(applicationService.uploadContent(tenantId, fileId, file, idempotencyKey));
    }

    /** 查询指定上传会话已落盘的分片序号，供前端断点续传跳过已上传分片。 */
    @GetMapping("/{fileId}/chunks")
    public CommonResponse<ConsoleFileChunksStatusResponse> listUploadedChunks(
            @PathVariable Long fileId, @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(applicationService.listUploadedChunks(tenantId, fileId));
    }

    /** 上传单个文件分片（大文件分片上传，单分片幂等覆写）。 */
    @PutMapping("/{fileId}/chunks/{chunkIndex}")
    public CommonResponse<ConsoleFileChunkUploadResponse> uploadChunk(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @PathVariable Long fileId,
            @PathVariable @Min(0) int chunkIndex,
            @RequestParam("tenantId") String tenantId,
            @RequestParam("totalChunks") @Min(1) @Max(10_000) int totalChunks,
            @RequestParam("file") MultipartFile chunk) {
        return responseFactory.success(
                applicationService.uploadChunk(tenantId, fileId, chunkIndex, totalChunks, chunk));
    }

    /** 合并所有分片到目标对象路径并清理暂存分片。 */
    @PostMapping("/{fileId}/chunks/complete")
    public CommonResponse<ConsoleFileOperationResponse> completeChunks(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @PathVariable Long fileId,
            @RequestParam("tenantId") String tenantId,
            @Valid @RequestBody ConsoleFileCompleteChunksRequest request) {
        return responseFactory.success(applicationService.completeChunks(tenantId, fileId, request));
    }

    /** 租户确认文件已到达。 */
    @PostMapping("/{fileId}/confirm-arrival")
    public CommonResponse<ConsoleFileOperationResponse> confirmArrival(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @PathVariable Long fileId,
            @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(applicationService.confirmArrival(tenantId, fileId, idempotencyKey));
    }
}
