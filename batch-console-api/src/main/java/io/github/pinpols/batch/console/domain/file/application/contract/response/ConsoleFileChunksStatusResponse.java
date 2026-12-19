package io.github.pinpols.batch.console.domain.file.application.contract.response;

import java.util.List;

/** 断点续传已上传分片查询响应。 */
public record ConsoleFileChunksStatusResponse(Long fileId, List<Integer> uploadedChunks) {}
