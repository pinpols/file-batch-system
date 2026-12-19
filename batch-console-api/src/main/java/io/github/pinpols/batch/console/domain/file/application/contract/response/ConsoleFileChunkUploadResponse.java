package io.github.pinpols.batch.console.domain.file.application.contract.response;

/** 单分片上传响应。 */
public record ConsoleFileChunkUploadResponse(Long fileId, Integer chunkIndex, Long size, String status) {}
