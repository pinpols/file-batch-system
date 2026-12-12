package io.github.pinpols.batch.common.health;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.storage.ObjectListing;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 对象存储启动冒烟自检:启动期对配置 bucket 真做一遍 put → exists → statSize → get → copy →
 * getFrom(后端支持 range 时) → list → presign → deleteMany 探针,
 * <b>fail-fast</b>(任一步不符即抛 {@link IllegalStateException},boot 失败)。
 *
 * <p>价值:把「换了对象存储后端(MinIO→SeaweedFS/RustFS 等)跑起来才发现不兼容/endpoint 错/bucket 无权限/path-style 或 checksum
 * 没配对」从<b>运行时惊吓</b>变成<b>启动期失败</b>。走 {@link BatchObjectStore} 抽象(含加密装饰层),验的是业务真用的整条路径, 不是裸 S3Client。
 *
 * <p>探针对象写在保留前缀 {@code __batch-startup-probe__/} 下、随机 key,自检完即删;即便中途失败也尽力清理。 由 {@code
 * BatchObjectStoreAutoConfiguration} 在 {@code batch.storage.startup-check.enabled=true}(默认)且存在
 * {@link BatchObjectStore} bean 时装配。
 */
@Slf4j
public class ObjectStoreStartupCheck implements ApplicationRunner {

    /** 启动探针 list 一次最多取回的对象数；探针前缀下只有本次写入的少量对象，100 足够命中。 */
    private static final int PROBE_LIST_MAX_KEYS = 100;

    private static final String PROBE_PREFIX = "__batch-startup-probe__/";

    private static final int PRESIGN_REACHABILITY_TIMEOUT_MILLIS = 3000;

    private final BatchObjectStore objectStore;
    private final String bucket;
    private final boolean verifyPresignReachable;

    public ObjectStoreStartupCheck(BatchObjectStore objectStore, String bucket) {
        this(objectStore, bucket, false);
    }

    public ObjectStoreStartupCheck(BatchObjectStore objectStore, String bucket, boolean verifyPresignReachable) {
        this.objectStore = objectStore;
        this.bucket = bucket;
        this.verifyPresignReachable = verifyPresignReachable;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (EmptyValues.isBlank(bucket)) {
            throw new IllegalStateException(
                    "object store startup check: bucket is not configured (batch.storage.s3.bucket)");
        }
        String key = PROBE_PREFIX + UUID.randomUUID();
        byte[] payload = ("batch-startup-probe-" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        try {
            try (InputStream probe = new ByteArrayInputStream(payload)) {
                objectStore.put(bucket, key, probe, payload.length, "text/plain");
            }

            if (!objectStore.exists(bucket, key)) {
                throw fail("put 后 exists 返回 false", key, null);
            }
            long size = objectStore.statSize(bucket, key);
            // 用 >= 而非 ==:加密装饰层(EncryptingObjectStore)的 statSize 返回密文字节数(含 magic+header+GCM tag),
            // 严格大于明文长度;这里只兜底「截断/空写」这类粗粒度故障,内容正确性由下面 get 解密后全等兜底。
            if (size < payload.length) {
                throw fail("statSize 偏小(明文 " + payload.length + " 字节,实得 " + size + ")疑似截断", key, null);
            }
            try (InputStream in = objectStore.get(bucket, key)) {
                byte[] got = in.readAllBytes();
                if (!Arrays.equals(got, payload)) {
                    throw fail("get 取回内容与写入不一致", key, null);
                }
            }
            verifyCopy(key, payload);
            if (objectStore.supportsRangeRead()) {
                verifyRangeRead(key, payload);
            }
            ObjectListing listing = objectStore.list(bucket, PROBE_PREFIX, null, PROBE_LIST_MAX_KEYS);
            boolean listed = listing.objects().stream().anyMatch(o -> key.equals(o.key()));
            if (!listed) {
                throw fail("list 未列出刚写入的探针对象", key, null);
            }
            String presignedUrl = objectStore.presign(bucket, key, Duration.ofMinutes(1));
            if (EmptyValues.isBlank(presignedUrl)) {
                throw fail("presign 返回空 URL", key, null);
            }
            if (verifyPresignReachable) {
                checkPresignedUrlReachable(presignedUrl, key);
            }
            log.info(
                    "object store startup check passed: bucket={}, backend reachable +"
                            + " put/get/copy/getFrom/list/presign/delete OK",
                    bucket);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw fail("探针 I/O 失败:" + ex.getMessage(), key, ex);
        } finally {
            // 尽力清理探针对象(即便上面失败)。
            try {
                objectStore.deleteMany(bucket, List.of(key));
            } catch (RuntimeException cleanupEx) {
                log.warn("object store startup probe cleanup failed: bucket={}, key={}", bucket, key, cleanupEx);
            }
        }
    }

    private void verifyCopy(String key, byte[] payload) {
        String copyKey = key + "-copy";
        try {
            objectStore.copy(bucket, key, copyKey);
            try (InputStream in = objectStore.get(bucket, copyKey)) {
                if (!Arrays.equals(in.readAllBytes(), payload)) {
                    throw fail("copy 后内容与源对象不一致", copyKey, null);
                }
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw fail("copy 校验失败:" + ex.getMessage(), copyKey, ex);
        } finally {
            try {
                objectStore.delete(bucket, copyKey);
            } catch (RuntimeException cleanupEx) {
                log.warn(
                        "object store startup probe copy cleanup failed: bucket={}, key={}",
                        bucket,
                        copyKey,
                        cleanupEx);
            }
        }
    }

    private void verifyRangeRead(String key, byte[] payload) {
        int offset = Math.min(5, payload.length / 2);
        byte[] expected = Arrays.copyOfRange(payload, offset, payload.length);
        try (InputStream in = objectStore.getFrom(bucket, key, offset)) {
            if (!Arrays.equals(in.readAllBytes(), expected)) {
                throw fail("getFrom 偏移读取内容不一致(offset=" + offset + ")", key, null);
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw fail("getFrom 校验失败:" + ex.getMessage(), key, ex);
        }
    }

    private void checkPresignedUrlReachable(String presignedUrl, String key) {
        if (!presignedUrl.startsWith("http://") && !presignedUrl.startsWith("https://")) {
            log.info("object store startup check: skip presign reachability for non-http URL");
            return;
        }
        HttpURLConnection connection = null;
        try {
            URI presignUri = URI.create(presignedUrl);
            URL presignUrl = presignUri.toURL();
            connection = (HttpURLConnection) presignUrl.openConnection();
            connection.setConnectTimeout(PRESIGN_REACHABILITY_TIMEOUT_MILLIS);
            connection.setReadTimeout(PRESIGN_REACHABILITY_TIMEOUT_MILLIS);
            connection.setRequestMethod("GET");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw fail("presign URL GET 返回 HTTP " + status, key, null);
            }
            log.info("object store startup check: presigned URL reachable (HTTP {})", status);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw fail("presign URL 可达性校验失败:" + ex.getMessage(), key, ex);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private IllegalStateException fail(String reason, String key, Exception cause) {
        String msg = "object store startup check failed("
                + reason
                + "):bucket="
                + bucket
                + ", probeKey="
                + key
                + ". Check the endpoint, credentials, and bucket permissions, and whether this S3-compatible backend requires path-style or checksum configuration.";
        return cause == null ? new IllegalStateException(msg) : new IllegalStateException(msg, cause);
    }
}
