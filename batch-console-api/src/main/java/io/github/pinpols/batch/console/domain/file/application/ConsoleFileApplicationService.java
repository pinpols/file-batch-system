package io.github.pinpols.batch.console.domain.file.application;

import java.util.List;

import org.springframework.web.multipart.MultipartFile;

import io.github.pinpols.batch.console.application.contract.response.file.ConsolePresignDownloadResponse;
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

/** 控制台文件治理应用服务：归档、删除、重派、预签名下载及到达组操作。 */
public interface ConsoleFileApplicationService {

    /** 归档文件记录。 */
    ConsoleFileOperationResponse archive(ArchiveFileRequest request, String idempotencyKey);

    /** 删除文件记录（逻辑或物理依编排器策略）。 */
    ConsoleFileOperationResponse delete(DeleteFileRequest request, String idempotencyKey);

    /** 重新派发文件处理任务。 */
    ConsoleFileOperationResponse redispatch(RedispatchFileRequest request, String idempotencyKey);

    /** 生成对象存储预签名下载 URL。 */
    ConsolePresignDownloadResponse presignDownload(PresignDownloadFileRequest request, String idempotencyKey);

    /** 对文件到达组执行批量动作（如确认、跳过等）。 */
    ConsoleFileOperationResponse operateArrivalGroup(FileArrivalGroupActionRequest request, String idempotencyKey);

    /** 生成对象存储预签名上传 URL（租户主动上传文件）。 */
    ConsoleFilePresignUploadResponse presignUpload(
            String tenantId,
            String channelCode,
            String fileName,
            ConsoleFileUploadBindingRequest binding,
            String idempotencyKey);

    /** 读取当前租户已启用的人工上传文件组目标。 */
    List<ConsoleFileUploadTargetResponse> listManualUploadTargets(String tenantId);

    /** 上传文件内容到统一对象存储。 */
    ConsoleFileOperationResponse uploadContent(String tenantId, Long fileId, MultipartFile file, String idempotencyKey);

    /** 查询指定上传会话已落盘的分片序号，用于断点续传。 */
    ConsoleFileChunksStatusResponse listUploadedChunks(String tenantId, Long fileId);

    /** 上传单个文件分片（幂等覆盖写同一分片序号）。 */
    ConsoleFileChunkUploadResponse uploadChunk(
            String tenantId, Long fileId, int chunkIndex, int totalChunks, MultipartFile chunk);

    /** 按分片序号合并所有分片到目标对象路径并清理暂存分片。 */
    ConsoleFileOperationResponse completeChunks(String tenantId, Long fileId, ConsoleFileCompleteChunksRequest request);

    /** 租户确认文件到达。 */
    ConsoleFileOperationResponse confirmArrival(String tenantId, Long fileId, String idempotencyKey);
}
