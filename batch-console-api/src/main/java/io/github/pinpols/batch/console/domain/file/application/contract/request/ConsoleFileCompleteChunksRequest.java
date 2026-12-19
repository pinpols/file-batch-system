package io.github.pinpols.batch.console.domain.file.application.contract.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 完成文件分片合并请求。 */
public record ConsoleFileCompleteChunksRequest(
        @NotNull @Min(1) @Max(10_000) Integer totalChunks, String contentType) {}
