package io.github.pinpols.batch.console.domain.file.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.storage.ObjectListing;
import io.github.pinpols.batch.common.storage.ObjectSummary;
import io.github.pinpols.batch.console.domain.file.infrastructure.ConsoleFileChunkUploadSupport.ChunkStorageTarget;

@DisplayName("控制台文件分片上传与断点续传支撑")
class ConsoleFileChunkUploadSupportTest {

    @Test
    @DisplayName("乱序上传分片、查询已传断点、按序合并落盘并清理暂存分片")
    void shouldUploadListMergeAndCleanupChunksInOrder() {
        InMemoryObjectStore store = new InMemoryObjectStore();
        String bucket = "batch-bucket";
        String tenantId = "tenant-a";
        Long fileId = 42L;
        String targetPath = "inbound/tenant-a/orders.csv";
        var target = new ChunkStorageTarget(store, bucket, tenantId, fileId);

        // 模拟断点续传：先传第 2 片和第 0 片
        var part2 = new MockMultipartFile(
                "file", "chunk-2", "application/octet-stream", "C3-tail".getBytes(StandardCharsets.UTF_8));
        var part0 = new MockMultipartFile(
                "file", "chunk-0", "application/octet-stream", "A1-head-".getBytes(StandardCharsets.UTF_8));
        var res2 = ConsoleFileChunkUploadSupport.uploadChunk(target, 2, 3, part2);
        var res0 = ConsoleFileChunkUploadSupport.uploadChunk(target, 0, 3, part0);
        assertThat(res2.status()).isEqualTo("CHUNK_UPLOADED");
        assertThat(res0.chunkIndex()).isZero();

        // 查询断点：返回升序已上传分片号 [0, 2]
        var status = ConsoleFileChunkUploadSupport.listUploadedChunks(target);
        assertThat(status.fileId()).isEqualTo(fileId);
        assertThat(status.uploadedChunks()).containsExactly(0, 2);

        // 缺片合并应拒绝
        assertThatThrownBy(() -> ConsoleFileChunkUploadSupport.completeChunks(target, targetPath, 3, "text/csv"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getMessageArgs())
                        .anySatisfy(arg -> assertThat(String.valueOf(arg)).contains("missing uploaded chunks")));

        // 补传缺失的第 1 片后合并
        var part1 = new MockMultipartFile(
                "file", "chunk-1", "application/octet-stream", "B2-mid-".getBytes(StandardCharsets.UTF_8));
        ConsoleFileChunkUploadSupport.uploadChunk(target, 1, 3, part1);
        var completed = ConsoleFileChunkUploadSupport.completeChunks(target, targetPath, 3, "text/csv");

        assertThat(completed.status()).isEqualTo("UPLOADED");
        assertThat(store.readUtf8(bucket, targetPath)).isEqualTo("A1-head-B2-mid-C3-tail");
        // 暂存分片已被清理
        assertThat(ConsoleFileChunkUploadSupport.listUploadedChunks(target).uploadedChunks())
                .isEmpty();
    }

    @Test
    @DisplayName("合并写入中途失败时，关闭流不会继续打开剩余未读分片")
    void shouldNotOpenRemainingChunks_whenMergeFailsMidway() {
        InMemoryObjectStore store = new InMemoryObjectStore();
        store.failOnPutTargetKey = "inbound/t1/fail.csv";
        var target = new ChunkStorageTarget(store, "b", "t1", 9L);
        ConsoleFileChunkUploadSupport.uploadChunk(
                target, 0, 3, new MockMultipartFile("file", "0", "application/octet-stream", "aaa".getBytes()));
        ConsoleFileChunkUploadSupport.uploadChunk(
                target, 1, 3, new MockMultipartFile("file", "1", "application/octet-stream", "bbb".getBytes()));
        ConsoleFileChunkUploadSupport.uploadChunk(
                target, 2, 3, new MockMultipartFile("file", "2", "application/octet-stream", "ccc".getBytes()));

        assertThatThrownBy(() -> ConsoleFileChunkUploadSupport.completeChunks(target, "inbound/t1/fail.csv", 3, null))
                .isInstanceOf(IllegalStateException.class);
        // 仅读了第 0 片即失败，不应打开第 1、2 片
        assertThat(store.openedKeys).containsExactly(ConsoleFileChunkUploadSupport.chunkKey("t1", 9L, 0));
    }

    @Test
    @DisplayName("越界分片序号与空分片应被拒绝")
    void shouldRejectInvalidChunkIndexOrEmptyChunk() {
        InMemoryObjectStore store = new InMemoryObjectStore();
        var target = new ChunkStorageTarget(store, "b", "t1", 1L);
        var empty = new MockMultipartFile("file", "empty", "application/octet-stream", new byte[0]);
        var nonEmpty = new MockMultipartFile("file", "ok", "application/octet-stream", new byte[] {1});

        assertThatThrownBy(() -> ConsoleFileChunkUploadSupport.uploadChunk(target, 0, 2, empty))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ConsoleFileChunkUploadSupport.uploadChunk(target, 2, 2, nonEmpty))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ConsoleFileChunkUploadSupport.uploadChunk(target, -1, 2, nonEmpty))
                .isInstanceOf(BizException.class);
    }

    private static final class InMemoryObjectStore implements BatchObjectStore {
        private final Map<String, byte[]> data = new LinkedHashMap<>();
        private final List<String> openedKeys = new ArrayList<>();
        private String failOnPutTargetKey;

        private String fullKey(String bucket, String key) {
            return bucket + ":" + key;
        }

        String readUtf8(String bucket, String key) {
            return new String(data.get(fullKey(bucket, key)), StandardCharsets.UTF_8);
        }

        @Override
        public void put(String bucket, String key, InputStream in, long size, String contentType) {
            try {
                if (key.equals(failOnPutTargetKey)) {
                    in.read();
                    throw new IllegalStateException("simulated downstream put failure");
                }
                byte[] bytes = in.readAllBytes();
                if (size >= 0 && bytes.length != size) {
                    throw new IllegalStateException("size mismatch");
                }
                data.put(fullKey(bucket, key), bytes);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void copy(String bucket, String srcKey, String dstKey) {
            data.put(fullKey(bucket, dstKey), data.get(fullKey(bucket, srcKey)));
        }

        @Override
        public void delete(String bucket, String key) {
            data.remove(fullKey(bucket, key));
        }

        @Override
        public InputStream get(String bucket, String key) {
            openedKeys.add(key);
            return new ByteArrayInputStream(data.get(fullKey(bucket, key)));
        }

        @Override
        public InputStream getFrom(String bucket, String key, long offset) {
            byte[] bytes = data.get(fullKey(bucket, key));
            return new ByteArrayInputStream(bytes, (int) offset, bytes.length - (int) offset);
        }

        @Override
        public long statSize(String bucket, String key) {
            return data.get(fullKey(bucket, key)).length;
        }

        @Override
        public boolean exists(String bucket, String key) {
            return data.containsKey(fullKey(bucket, key));
        }

        @Override
        public ObjectListing list(String bucket, String prefix, String afterMarker, int maxKeys) {
            String bucketPrefix = bucket + ":";
            List<ObjectSummary> items = new ArrayList<>();
            data.keySet().stream()
                    .filter(k -> k.startsWith(bucketPrefix))
                    .map(k -> k.substring(bucketPrefix.length()))
                    .filter(k -> k.startsWith(prefix))
                    .sorted(Comparator.naturalOrder())
                    .filter(k -> afterMarker == null || k.compareTo(afterMarker) > 0)
                    .limit(maxKeys)
                    .forEach(k ->
                            items.add(new ObjectSummary(k, data.get(fullKey(bucket, k)).length, Instant.EPOCH, null)));
            return new ObjectListing(items, null);
        }

        @Override
        public String presign(String bucket, String key, Duration ttl) {
            return "https://example.invalid/" + key;
        }
    }
}
