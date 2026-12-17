package io.github.pinpols.batch.orchestrator.infrastructure.storage;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.dryrun.DryRunFinding;
import io.github.pinpols.batch.orchestrator.application.service.dryrun.DryRunObjectStorageProbe;

/** 对象存储 dry-run 探测适配器，经统一 {@link BatchObjectStore} 端口负责 bucket 命名校验和存在性检查。 */
@Component
public final class S3DryRunObjectStorageProbe implements DryRunObjectStorageProbe {

    private static final String SCOPE_EXECUTION = "execution";
    private static final Pattern S3_BUCKET_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$");

    private final ObjectProvider<BatchObjectStore> objectStoreProvider;
    private final ObjectProvider<S3StorageProperties> s3PropertiesProvider;

    public S3DryRunObjectStorageProbe(
            ObjectProvider<BatchObjectStore> objectStoreProvider,
            ObjectProvider<S3StorageProperties> s3PropertiesProvider) {
        this.objectStoreProvider = objectStoreProvider;
        this.s3PropertiesProvider = s3PropertiesProvider;
    }

    @Override
    // S2259 无法识别 EmptyValues 对 ObjectProvider 可空结果的保护。
    @SuppressWarnings("java:S2259")
    public int probe(Map<String, Object> params, List<DryRunFinding> findings) {
        String bucket = stringValue(params, "s3Bucket");
        if (!EmptyValues.hasText(bucket)) {
            S3StorageProperties properties = s3PropertiesProvider.getIfAvailable();
            bucket = properties == null ? null : properties.getBucket();
        }
        if (!EmptyValues.hasText(bucket)) {
            return 0;
        }
        if (!S3_BUCKET_PATTERN.matcher(bucket).matches()) {
            findings.add(DryRunFinding.error(
                    "EXEC_S3_BUCKET_INVALID",
                    SCOPE_EXECUTION,
                    "s3 bucket name does not match DNS-style rule: " + bucket,
                    bucket));
            return 1;
        }
        BatchObjectStore objectStore = objectStoreProvider.getIfAvailable();
        if (objectStore == null) {
            findings.add(DryRunFinding.warn(
                    "EXEC_S3_CLIENT_UNAVAILABLE",
                    SCOPE_EXECUTION,
                    "BatchObjectStore bean unavailable; bucket name passed regex only",
                    bucket));
            return 1;
        }
        probeBucket(objectStore, bucket, findings);
        return 1;
    }

    private void probeBucket(BatchObjectStore objectStore, String bucket, List<DryRunFinding> findings) {
        try {
            boolean exists = objectStore.bucketExists(bucket);
            if (exists) {
                findings.add(DryRunFinding.pass("EXEC_S3_BUCKET_OK", SCOPE_EXECUTION, "s3 bucket exists: " + bucket));
            } else {
                findings.add(DryRunFinding.error(
                        "EXEC_S3_BUCKET_MISSING", SCOPE_EXECUTION, "s3 bucket not found: " + bucket, bucket));
            }
        } catch (Exception ex) {
            findings.add(DryRunFinding.warn(
                    "EXEC_S3_PROBE_FAILED", SCOPE_EXECUTION, "s3 probe failed: " + ex.getMessage(), bucket));
        }
    }

    private static String stringValue(Map<String, Object> params, String key) {
        Object raw = params == null ? null : params.get(key);
        return raw instanceof String string ? string : null;
    }
}
