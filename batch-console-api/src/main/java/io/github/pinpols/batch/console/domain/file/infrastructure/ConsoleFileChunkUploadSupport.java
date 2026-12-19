package io.github.pinpols.batch.console.domain.file.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.multipart.MultipartFile;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.storage.ObjectListing;
import io.github.pinpols.batch.common.storage.ObjectSummary;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunkUploadResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileChunksStatusResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileOperationResponse;

/**
 * 控制台文件分片上传与断点续传支撑：分片暂存在统一对象存储前缀下，天然支持多实例水平扩展、 S3/Filesystem/加密存储透明兼容与单分片幂等重传。
 */
@Slf4j
final class ConsoleFileChunkUploadSupport {

    static final int MAX_TOTAL_CHUNKS = 10_000;
    static final long MAX_CHUNK_BYTES = 32L * 1024 * 1024;
    private static final int LIST_PAGE_SIZE = 1000;
    private static final Pattern PART_SUFFIX_PATTERN = Pattern.compile("part-(\\d+)$");

    record ChunkStorageTarget(BatchObjectStore objectStore, String bucket, String tenantId, Long fileId) {}

    private ConsoleFileChunkUploadSupport() {}

    static String chunkPrefix(String tenantId, Long fileId) {
        return ".upload-chunks/" + tenantId + "/" + fileId + "/";
    }

    static String chunkKey(String tenantId, Long fileId, int chunkIndex) {
        return chunkPrefix(tenantId, fileId) + String.format("part-%06d", chunkIndex);
    }

    static ConsoleFileChunksStatusResponse listUploadedChunks(ChunkStorageTarget target) {
        List<Integer> uploaded = new ArrayList<>(listChunkSummaries(target).keySet());
        Collections.sort(uploaded);
        return new ConsoleFileChunksStatusResponse(target.fileId(), List.copyOf(uploaded));
    }

    static ConsoleFileChunkUploadResponse uploadChunk(
            ChunkStorageTarget target, int chunkIndex, int totalChunks, MultipartFile chunk) {
        validateChunkBounds(chunkIndex, totalChunks);
        if (chunk == null || chunk.isEmpty()) { // empty-check: allow - MultipartFile#isEmpty
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.file.content_required");
        }
        if (chunk.getSize() > MAX_CHUNK_BYTES) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "chunk size exceeds 32 MB limit");
        }
        String key = chunkKey(target.tenantId(), target.fileId(), chunkIndex);
        try (InputStream inputStream = chunk.getInputStream()) {
            target.objectStore().put(target.bucket(), key, inputStream, chunk.getSize(), "application/octet-stream");
            return new ConsoleFileChunkUploadResponse(target.fileId(), chunkIndex, chunk.getSize(), "CHUNK_UPLOADED");
        } catch (IOException exception) {
            throw new IllegalStateException("failed to read uploaded chunk stream", exception);
        }
    }

    static ConsoleFileOperationResponse completeChunks(
            ChunkStorageTarget target, String targetStoragePath, int totalChunks, String contentType) {
        if (totalChunks < 1 || totalChunks > MAX_TOTAL_CHUNKS) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "totalChunks must be between 1 and " + MAX_TOTAL_CHUNKS);
        }
        // 一次分页列举拿到全部已上传分片与精确大小，避免对每个分片发 exists + statSize（O(2N) HEAD）。
        Map<Integer, ObjectSummary> uploadedByIndex = listChunkSummaries(target);
        List<String> partKeys = new ArrayList<>(totalChunks);
        List<Integer> missing = new ArrayList<>();
        long totalBytes = 0L;
        for (int index = 0; index < totalChunks; index++) {
            ObjectSummary summary = uploadedByIndex.get(index);
            if (summary == null) {
                missing.add(index);
                continue;
            }
            partKeys.add(summary.key());
            totalBytes += summary.size();
        }
        if (EmptyValues.isNotEmpty(missing)) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "missing uploaded chunks: " + missing);
        }
        if (totalBytes <= 0L) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.file.content_required");
        }
        String resolvedContentType = EmptyValues.hasText(contentType) ? contentType : "application/octet-stream";
        try (InputStream combined = new ChainedChunkInputStream(target.objectStore(), target.bucket(), partKeys)) {
            target.objectStore().put(target.bucket(), targetStoragePath, combined, totalBytes, resolvedContentType);
        } catch (IOException exception) {
            throw new IllegalStateException("failed to merge uploaded chunks", exception);
        }
        cleanupChunksBestEffort(target, partKeys);
        return new ConsoleFileOperationResponse("UPLOADED");
    }

    private static Map<Integer, ObjectSummary> listChunkSummaries(ChunkStorageTarget target) {
        String prefix = chunkPrefix(target.tenantId(), target.fileId());
        Map<Integer, ObjectSummary> byIndex = new LinkedHashMap<>();
        String marker = null;
        while (true) {
            ObjectListing listing = target.objectStore().list(target.bucket(), prefix, marker, LIST_PAGE_SIZE);
            if (listing != null && listing.objects() != null) {
                for (ObjectSummary item : listing.objects()) {
                    Integer index = parseChunkIndex(item.key());
                    if (index != null) {
                        byIndex.put(index, item);
                    }
                }
            }
            if (listing == null || EmptyValues.isBlank(listing.nextMarker())) {
                break;
            }
            marker = listing.nextMarker();
        }
        return byIndex;
    }

    private static void validateChunkBounds(int chunkIndex, int totalChunks) {
        if (totalChunks < 1 || totalChunks > MAX_TOTAL_CHUNKS) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "totalChunks must be between 1 and " + MAX_TOTAL_CHUNKS);
        }
        if (chunkIndex < 0 || chunkIndex >= totalChunks) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT,
                    ResultCode.INVALID_ARGUMENT.detailKey(),
                    "chunkIndex out of range: " + chunkIndex);
        }
    }

    private static Integer parseChunkIndex(String key) {
        if (EmptyValues.isBlank(key)) {
            return null;
        }
        Matcher matcher = PART_SUFFIX_PATTERN.matcher(key);
        if (!matcher.find()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static void cleanupChunksBestEffort(ChunkStorageTarget target, List<String> partKeys) {
        try {
            target.objectStore().deleteMany(target.bucket(), partKeys);
        } catch (RuntimeException exception) {
            log.warn(
                    "failed to clean up temporary chunks for fileId={}: {}",
                    target.fileId(),
                    SwallowedExceptionLogger.summary(exception));
        }
    }

    /**
     * 按需逐片打开并拼接对象流；相比 JDK SequenceInputStream，close() 只关闭当前已打开流，
     * 不会在异常中止时把剩余未读分片全部打开再关闭。
     */
    private static final class ChainedChunkInputStream extends InputStream {

        private final BatchObjectStore objectStore;
        private final String bucket;
        private final List<String> keys;
        private int cursor = 0;
        private InputStream current;
        private boolean closed = false;

        private ChainedChunkInputStream(BatchObjectStore objectStore, String bucket, List<String> keys) {
            this.objectStore = objectStore;
            this.bucket = bucket;
            this.keys = keys;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            int count = read(single, 0, 1);
            return count == -1 ? -1 : (single[0] & 0xFF);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (closed) {
                throw new IOException("stream closed");
            }
            if (length == 0) {
                return 0;
            }
            while (true) {
                if (current == null) {
                    if (cursor >= keys.size()) {
                        return -1;
                    }
                    current = objectStore.get(bucket, keys.get(cursor++));
                }
                int readBytes = current.read(buffer, offset, length);
                if (readBytes != -1) {
                    return readBytes;
                }
                current.close();
                current = null;
            }
        }

        @Override
        public void close() throws IOException {
            closed = true;
            if (current != null) {
                InputStream toClose = current;
                current = null;
                toClose.close();
            }
        }
    }
}
