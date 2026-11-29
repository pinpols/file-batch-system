package io.github.pinpols.batch.worker.exports.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.health.S3HealthIndicator;
import io.github.pinpols.batch.common.service.BatchObjectCryptoService;
import io.github.pinpols.batch.common.storage.ObjectStoreException;
import io.github.pinpols.batch.common.storage.S3ObjectStore;
import io.github.pinpols.batch.testing.OrchestratorWireMockSupport;
import io.github.pinpols.batch.testing.chaos.AbstractChaosIntegrationTest;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.exports.BatchWorkerExportApplication;
import io.github.pinpols.batch.worker.exports.domain.ExportJobContext;
import io.github.pinpols.batch.worker.exports.domain.ExportPayload;
import io.github.pinpols.batch.worker.exports.domain.ExportStageResult;
import io.github.pinpols.batch.worker.exports.infrastructure.S3ExportStorage;
import io.github.pinpols.batch.worker.exports.stage.ExportRuntimeKeys;
import io.github.pinpols.batch.worker.exports.stage.RegisterStep;
import io.github.pinpols.batch.worker.exports.stage.StoreStep;
import io.github.pinpols.batch.worker.exports.stage.format.ExportFormatStrategyRegistry;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 对象存储不可用故障演练混沌集成测试（MinIO + Toxiproxy + PostgreSQL）。
 *
 * <p>验证对象存储停机（TCP reset + 禁连）与网络超时（downstream latency > socketTimeout）期间，
 * {@link S3ObjectStore}、{@link S3HealthIndicator} 及 Export {@link StoreStep}/{@link RegisterStep}
 * 均严格 fail-closed、不误判不存在、不污染 {@code batch.file_record}，并在对象存储恢复后重跑幂等收敛。
 */
@SpringBootTest(
        classes = BatchWorkerExportApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIf("s3BackendActive")
@DisplayName("对象存储不可用故障演练(MinIO + Toxiproxy):停机与超时下的上传下载探针边界、Export 产物登记隔离及恢复重跑收敛")
class ObjectStoreFaultDrillChaosIT extends AbstractChaosIntegrationTest {

    @DynamicPropertySource
    static void orchestratorStub(DynamicPropertyRegistry registry) {
        OrchestratorWireMockSupport.registerOrchestratorBaseUrls(registry);
    }

    @Autowired
    private BatchObjectCryptoService cryptoService;

    @Autowired
    private ExportFormatStrategyRegistry formatStrategyRegistry;

    @Autowired
    private PlatformFileRecordRepository fileRecords;

    @Autowired
    private RegisterStep registerStep;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("对象存储停机时上传、下载、偏移读、元信息与存在性检查均 fail-closed，探针转 DOWN；恢复后原对象可读且新上传成功")
    void shouldFailClosedAndRecoverOnUploadDownloadAndHealth_whenObjectStoreDown() throws Exception {
        String bucket = s3Bucket();
        String existingKey = "drill/down-existing-" + UUID.randomUUID() + ".txt";
        String downUploadKey = "drill/down-upload-" + UUID.randomUUID() + ".txt";
        String recoveredKey = "drill/down-recovered-" + UUID.randomUUID() + ".txt";
        byte[] existingBody = "baseline-before-outage".getBytes(StandardCharsets.UTF_8);
        byte[] newBody = "uploaded-after-recovery".getBytes(StandardCharsets.UTF_8);

        try (ProxiedS3Bundle bundle = createProxiedS3Bundle(600, 800, 1)) {
            S3ObjectStore store = bundle.objectStore();
            S3HealthIndicator healthIndicator = bundle.healthIndicator();

            // 故障前基线：上传、存在性、大小、下载与健康探针均正常
            store.put(bucket, existingKey, new ByteArrayInputStream(existingBody), existingBody.length, "text/plain");
            assertThat(store.exists(bucket, existingKey)).isTrue();
            assertThat(store.statSize(bucket, existingKey)).isEqualTo(existingBody.length);
            assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.UP);

            withDown(ProxyTarget.OBJECT_STORE, () -> {
                assertThatThrownBy(() -> store.put(
                                bucket, downUploadKey, new ByteArrayInputStream(newBody), newBody.length, "text/plain"))
                        .isInstanceOf(ObjectStoreException.class);
                assertThatThrownBy(() -> store.get(bucket, existingKey)).isInstanceOf(ObjectStoreException.class);
                assertThatThrownBy(() -> store.getFrom(bucket, existingKey, 4))
                        .isInstanceOf(ObjectStoreException.class);
                assertThatThrownBy(() -> store.statSize(bucket, existingKey)).isInstanceOf(ObjectStoreException.class);
                // 关键不变量：连接失败不得被误判为对象不存在（false）
                assertThatThrownBy(() -> store.exists(bucket, existingKey)).isInstanceOf(ObjectStoreException.class);
                assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.DOWN);
            });

            // 恢复后：探针恢复 UP，故障前对象完整可读，故障期失败的键未产生脏对象，新上传成功
            assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.UP);
            assertThat(store.exists(bucket, downUploadKey)).isFalse();
            try (InputStream in = store.get(bucket, existingKey)) {
                assertThat(in.readAllBytes()).isEqualTo(existingBody);
            }
            store.put(bucket, recoveredKey, new ByteArrayInputStream(newBody), newBody.length, "text/plain");
            try (InputStream in = store.get(bucket, recoveredKey)) {
                assertThat(in.readAllBytes()).isEqualTo(newBody);
            }

            store.delete(bucket, existingKey);
            store.delete(bucket, recoveredKey);
        }
    }

    @Test
    @DisplayName("对象存储响应超时超过 socketTimeout 时上传与下载在有界时间内失败、探针转 DOWN；延迟解除后自动恢复")
    void shouldFailWithinBoundedTimeoutAndRecover_whenObjectStoreTimesOut() throws Exception {
        String bucket = s3Bucket();
        String existingKey = "drill/timeout-existing-" + UUID.randomUUID() + ".txt";
        String timeoutUploadKey = "drill/timeout-upload-" + UUID.randomUUID() + ".txt";
        byte[] payload = "timeout-drill-payload".getBytes(StandardCharsets.UTF_8);

        try (ProxiedS3Bundle bundle = createProxiedS3Bundle(500, 600, 1)) {
            S3ObjectStore store = bundle.objectStore();
            S3HealthIndicator healthIndicator = bundle.healthIndicator();

            store.put(bucket, existingKey, new ByteArrayInputStream(payload), payload.length, "text/plain");
            assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.UP);

            withLatency(ProxyTarget.OBJECT_STORE, Duration.ofSeconds(3), () -> {
                long putStartNanos = System.nanoTime();
                assertThatThrownBy(() -> store.put(
                                bucket,
                                timeoutUploadKey,
                                new ByteArrayInputStream(payload),
                                payload.length,
                                "text/plain"))
                        .isInstanceOf(ObjectStoreException.class);
                Duration putElapsed = Duration.ofNanos(System.nanoTime() - putStartNanos);
                assertThat(putElapsed).isLessThan(Duration.ofSeconds(5));

                long getStartNanos = System.nanoTime();
                assertThatThrownBy(() -> store.get(bucket, existingKey)).isInstanceOf(ObjectStoreException.class);
                Duration getElapsed = Duration.ofNanos(System.nanoTime() - getStartNanos);
                assertThat(getElapsed).isLessThan(Duration.ofSeconds(5));

                assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.DOWN);
            });

            // 延迟解除后自动恢复
            assertThat(healthIndicator.health().getStatus()).isEqualTo(Status.UP);
            try (InputStream in = store.get(bucket, existingKey)) {
                assertThat(in.readAllBytes()).isEqualTo(payload);
            }
            store.put(bucket, timeoutUploadKey, new ByteArrayInputStream(payload), payload.length, "text/plain");
            assertThat(store.exists(bucket, timeoutUploadKey)).isTrue();

            store.delete(bucket, existingKey);
            store.delete(bucket, timeoutUploadKey);
        }
    }

    @Test
    @DisplayName("对象存储停机时 Export 存储阶段失败且不产生 file_record 脏登记，恢复后重跑完成上传、登记与幂等复用")
    void shouldFailExportStoreWithoutDirtyRegistrationAndConvergeAfterRecovery() throws Exception {
        String tenantId =
                "drill_exp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String bucket = s3Bucket();
        String objectName = "export/drill/" + tenantId + "/settlement.json";
        long jobInstanceId = 9001L;
        byte[] exportBytes = "{\"batchNo\":\"DRILL-001\",\"rows\":2}".getBytes(StandardCharsets.UTF_8);
        String expectedSha256 =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(exportBytes));
        Path generatedFile = Files.createTempFile("export-fault-drill-", ".json");
        Path retryGeneratedFile = Files.createTempFile("export-fault-drill-retry-", ".json");
        Files.write(generatedFile, exportBytes);
        Files.writeString(retryGeneratedFile, "{\"batchNo\":\"DRILL-001\",\"rows\":999}");

        final String countFileRecordSql = """
                select count(*) from batch.file_record
                where tenant_id = ? and storage_bucket = ? and storage_path = ?
                """;
        final String selectFileRecordSql = """
                select id, file_size_bytes, checksum_value, file_status
                from batch.file_record
                where tenant_id = ? and storage_bucket = ? and storage_path = ?
                """;
        final String deleteFileRecordSql = """
                delete from batch.file_record where tenant_id = ? and storage_path = ?
                """;

        try (ProxiedS3Bundle bundle = createProxiedS3Bundle(600, 800, 1)) {
            S3ExportStorage proxiedExportStorage = new S3ExportStorage(bundle.properties(), bundle.objectStore());
            StoreStep proxiedStoreStep = new StoreStep(
                    proxiedExportStorage, cryptoService, formatStrategyRegistry, fileRecords, bundle.properties());

            ExportJobContext context =
                    buildExportContext(tenantId, jobInstanceId, objectName, generatedFile, exportBytes.length);

            // 1. 故障期：对象存储不可用，StoreStep 明确失败，本地文件保留，不产生任何 file_record 脏登记
            withDown(ProxyTarget.OBJECT_STORE, () -> {
                ExportStageResult failedStore = proxiedStoreStep.execute(context);
                assertThat(failedStore.success()).isFalse();
                assertThat(failedStore.code()).isEqualTo("EXPORT_STORE_FAILED");
                assertThat(failedStore.errorKey()).isEqualTo("error.export.store.failed");
                assertThat(generatedFile).exists();
                Long countDuringOutage =
                        jdbcTemplate.queryForObject(countFileRecordSql, Long.class, tenantId, bucket, objectName);
                assertThat(countDuringOutage).isZero();
            });

            // 2. 恢复后重跑：StoreStep -> RegisterStep 完整成功并落库
            ExportStageResult recoveredStore = proxiedStoreStep.execute(context);
            assertThat(recoveredStore.success()).isTrue();
            assertThat(proxiedExportStorage.objectExists(objectName)).isTrue();
            assertThat(proxiedExportStorage.sha256Hex(objectName)).isEqualTo(expectedSha256);

            ExportStageResult registered = registerStep.execute(context);
            assertThat(registered.success()).isTrue();

            Map<String, Object> recordAfterRecovery =
                    jdbcTemplate.queryForMap(selectFileRecordSql, tenantId, bucket, objectName);
            long registeredFileId = ((Number) recordAfterRecovery.get("id")).longValue();
            long registeredFileSize = ((Number) recordAfterRecovery.get("file_size_bytes")).longValue();
            assertThat(registeredFileSize).isEqualTo(exportBytes.length);
            assertThat(recordAfterRecovery.get("checksum_value")).isEqualTo(expectedSha256);
            assertThat(recordAfterRecovery.get("file_status")).isEqualTo("GENERATED");

            // 3. 恢复后二次重跑（模拟重试/重投）：StoreStep + RegisterStep 幂等复用已登记产物，不覆盖对象也不重复登记
            ExportJobContext retryContext = buildExportContext(
                    tenantId, jobInstanceId, objectName, retryGeneratedFile, Files.size(retryGeneratedFile));
            ExportStageResult retryStore = proxiedStoreStep.execute(retryContext);
            assertThat(retryStore.success()).isTrue();
            ExportStageResult retryRegister = registerStep.execute(retryContext);
            assertThat(retryRegister.success()).isTrue();

            Long finalRecordCount =
                    jdbcTemplate.queryForObject(countFileRecordSql, Long.class, tenantId, bucket, objectName);
            assertThat(finalRecordCount).isEqualTo(1L);
            Map<String, Object> recordAfterRetry =
                    jdbcTemplate.queryForMap(selectFileRecordSql, tenantId, bucket, objectName);
            long retryFileId = ((Number) recordAfterRetry.get("id")).longValue();
            assertThat(retryFileId).isEqualTo(registeredFileId);
            assertThat(proxiedExportStorage.sha256Hex(objectName)).isEqualTo(expectedSha256);

            proxiedExportStorage.removeObject(objectName);
        } finally {
            jdbcTemplate.update(deleteFileRecordSql, tenantId, objectName);
            Files.deleteIfExists(generatedFile);
            Files.deleteIfExists(retryGeneratedFile);
        }
    }

    private ExportJobContext buildExportContext(
            String tenantId, long jobInstanceId, String objectName, Path generatedFile, long fileSizeBytes) {
        ExportJobContext context = new ExportJobContext();
        context.setTenantId(tenantId);
        context.setJobCode("EXPORT_FAULT_DRILL");
        context.setWorkerId("export-fault-drill-worker");
        context.getAttributes().put(PipelineRuntimeKeys.JOB_INSTANCE_ID, jobInstanceId);
        context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generatedFile.toString());
        context.getAttributes().put(PipelineRuntimeKeys.FILE_SIZE_BYTES, fileSizeBytes);
        context.getAttributes().put(PipelineRuntimeKeys.OBJECT_NAME, objectName);
        context.getAttributes().put(PipelineRuntimeKeys.FILE_NAME, "settlement.json");
        context.getAttributes().put(PipelineRuntimeKeys.TRACE_ID, tenantId);
        context.getAttributes().put(ExportRuntimeKeys.EXPORT_DATA_REF, "jdbc_mapped_export");
        context.getAttributes().put(ExportRuntimeKeys.EXPORT_BATCH, Map.of("id", 1L));
        ExportPayload payload = new ExportPayload(
                null,
                "EXPORT_FAULT_DRILL",
                "TEST_TEMPLATE",
                "DRILL-001",
                "settlement.json",
                objectName,
                null,
                null,
                false,
                null,
                Map.of());
        context.getAttributes().put(ExportRuntimeKeys.EXPORT_PAYLOAD, payload);
        return context;
    }

    private ProxiedS3Bundle createProxiedS3Bundle(int connectTimeoutMs, int readTimeoutMs, int maxAttempts) {
        String proxiedEndpoint = s3ProxiedEndpoint();
        String bucket = s3Bucket();
        StaticCredentialsProvider credentials =
                StaticCredentialsProvider.create(AwsBasicCredentials.create(s3AccessKey(), s3SecretKey()));
        S3Client s3Client = S3Client.builder()
                .endpointOverride(URI.create(proxiedEndpoint))
                .credentialsProvider(credentials)
                .forcePathStyle(true)
                .region(Region.of(s3Region()))
                .httpClientBuilder(Apache5HttpClient.builder()
                        .connectionTimeout(Duration.ofMillis(connectTimeoutMs))
                        .socketTimeout(Duration.ofMillis(readTimeoutMs)))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
                                .maxAttempts(maxAttempts)
                                .build())
                        .build())
                .build();
        S3Presigner presigner = S3Presigner.builder()
                .endpointOverride(URI.create(proxiedEndpoint))
                .credentialsProvider(credentials)
                .serviceConfiguration(
                        S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .region(Region.of(s3Region()))
                .build();
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint(proxiedEndpoint);
        properties.setAccessKey(s3AccessKey());
        properties.setSecretKey(s3SecretKey());
        properties.setBucket(bucket);
        properties.setRegion(s3Region());
        properties.setAutoCreateBucket(true);
        properties.setConnectTimeoutMs(connectTimeoutMs);
        properties.setReadTimeoutMs(readTimeoutMs);
        properties.setMaxAttempts(maxAttempts);

        S3ObjectStore store = new S3ObjectStore(s3Client, presigner, properties);
        S3HealthIndicator healthIndicator = new S3HealthIndicator(s3Client, properties);
        return new ProxiedS3Bundle(s3Client, presigner, properties, store, healthIndicator);
    }

    private record ProxiedS3Bundle(
            S3Client s3Client,
            S3Presigner presigner,
            S3StorageProperties properties,
            S3ObjectStore objectStore,
            S3HealthIndicator healthIndicator)
            implements AutoCloseable {

        @Override
        public void close() {
            presigner.close();
            s3Client.close();
        }
    }
}
