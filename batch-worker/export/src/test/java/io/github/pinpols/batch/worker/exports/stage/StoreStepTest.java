package io.github.pinpols.batch.worker.exports.stage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.bouncycastle.bcpg.ArmoredOutputStream;
import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator;
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters;
import org.bouncycastle.openpgp.PGPEncryptedData;
import org.bouncycastle.openpgp.PGPKeyPair;
import org.bouncycastle.openpgp.PGPKeyRingGenerator;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider;
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.security.OpenPgpCryptoSupport;
import io.github.pinpols.batch.common.service.BatchObjectCryptoService;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.exports.domain.ExportJobContext;
import io.github.pinpols.batch.worker.exports.infrastructure.S3ExportStorage;

@DisplayName("导出存储阶段单测:校验和确认,加密上传,失败清理与演练语义")
class StoreStepTest {

    @ParameterizedTest
    @DisplayName("加密或上传失败时删除加密副本,保留原始生成文件")
    @ValueSource(booleans = {true, false})
    void shouldDeleteEncryptedCopy_whenEncryptionOrUploadFails(boolean failEncryption) throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        when(crypto.shouldEncrypt(any())).thenReturn(true);
        when(crypto.resolveKeyRef(any())).thenReturn("key");
        AtomicReference<Path> encrypted = new AtomicReference<>();
        when(crypto.encrypt(any(Path.class), any(Path.class), anyString())).thenAnswer(invocation -> {
            Path target = invocation.getArgument(1);
            encrypted.set(target);
            Files.writeString(target, "partial cipher text");
            if (failEncryption) throw new IllegalStateException("encryption failure");
            return target;
        });
        if (!failEncryption) {
            when(storage.writeObject(anyString(), any(Path.class), anyString()))
                    .thenThrow(new IllegalStateException("upload failure"));
        }
        Path generated = Files.createTempFile("export-cleanup-test-", ".json");
        try {
            Files.writeString(generated, "{}");
            ExportJobContext context = new ExportJobContext();
            context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
            assertThat(new StoreStep(storage, crypto).execute(context).success())
                    .isFalse();
            assertThat(encrypted.get()).doesNotExist();
            assertThat(generated).exists();
        } finally {
            Files.deleteIfExists(generated);
            if (encrypted.get() != null) Files.deleteIfExists(encrypted.get());
        }
    }

    @Test
    @DisplayName("演练模式只计算校验和,不上传不加密也不触碰存储")
    void execute_dryRunComputesChecksumWithoutUploadingOrEncrypting() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        Path generated = Files.createTempFile("export-dry-run-", ".json");
        Files.writeString(generated, "{\"dryRun\":true}");
        ExportJobContext context = new ExportJobContext();
        context.getAttributes().put(PipelineRuntimeKeys.DRY_RUN, true);
        context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());

        try {
            var result = new StoreStep(storage, crypto).execute(context);

            assertThat(result.success()).isTrue();
            assertThat(context.getAttributes())
                    .containsEntry(PipelineRuntimeKeys.OBJECT_NAME, "dry-run/no-upload")
                    .containsEntry(PipelineRuntimeKeys.EXPORT_STORE_COMMITTED, Boolean.TRUE)
                    .containsEntry("checksumType", "SHA-256");
            verifyNoInteractions(storage, crypto);
            assertThat(generated).doesNotExist();
        } finally {
            Files.deleteIfExists(generated);
        }
    }

    @Test
    @DisplayName("演练生成文件无法读取时报告失败且不标记存储完成")
    void execute_dryRunReportsFailure_whenGeneratedFileCannotBeRead() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        Path directory = Files.createTempDirectory("export-dry-run-unreadable-");
        Path child = Files.writeString(directory.resolve("child"), "data");
        try {
            ExportJobContext context = new ExportJobContext();
            context.getAttributes().put(PipelineRuntimeKeys.DRY_RUN, true);
            context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, directory.toString());
            var result = new StoreStep(storage, crypto).execute(context);
            assertThat(result.success()).isFalse();
            assertThat(result.code()).isEqualTo("EXPORT_STORE_FAILED");
            assertThat(context.getAttributes()).doesNotContainKey(PipelineRuntimeKeys.EXPORT_STORE_COMMITTED);
            verifyNoInteractions(storage, crypto);
        } finally {
            Files.deleteIfExists(child);
            Files.deleteIfExists(directory);
        }
    }

    @Test
    @DisplayName("缺少生成文件路径时返回存储阶段非法,不发起上传")
    void execute_returnsInvalid_whenGeneratedFilePathMissing() {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        StoreStep step = new StoreStep(storage, crypto);

        ExportJobContext ctx = new ExportJobContext();
        ctx.setTenantId("t1");

        var result = step.execute(ctx);

        assertThat(result.success()).isFalse();
        assertThat(result.code()).isEqualTo("EXPORT_STORE_INVALID");
        verify(storage, never()).writeObject(anyString(), any(Path.class), anyString());
    }

    @Test
    @DisplayName("生成文件在磁盘上不存在时返回存储阶段非法")
    void execute_returnsInvalid_whenGeneratedFileMissingOnDisk() {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        StoreStep step = new StoreStep(storage, crypto);

        ExportJobContext ctx = new ExportJobContext();
        ctx.setTenantId("t1");
        ctx.getAttributes()
                .put(PipelineRuntimeKeys.GENERATED_FILE_PATH, "/tmp/not-exist-" + System.nanoTime() + ".json");

        var result = step.execute(ctx);

        assertThat(result.success()).isFalse();
        assertThat(result.code()).isEqualTo("EXPORT_STORE_INVALID");
        verify(storage, never()).writeObject(anyString(), any(Path.class), anyString());
    }

    @Test
    @DisplayName("校验和一致时上传并转正对象,随后删除本地生成文件")
    void execute_uploadsAndPromotes_whenDigestMatches_andDeletesLocalFile() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        when(crypto.shouldEncrypt(any())).thenReturn(false);

        StoreStep step = new StoreStep(storage, crypto);

        Path generated = Files.createTempFile("export-generated-", ".json");
        Files.writeString(generated, "{\"ok\":true}");
        long generatedSize = Files.size(generated);

        // 临时对象和最终对象的 sha256 均应与本地文件计算出的摘要一致。
        // 该方法依次调用 sha256Hex(tempKey) 和 sha256Hex(objectName)。
        when(storage.writeObject(anyString(), eq(generated), anyString())).thenReturn("tmp.part");
        // 事先无法确定 expectedSha，因此应回显 StoreStep 计算出的摘要，
        // back via Answer-like behavior isn't available here; instead compute it ourselves:
        String expectedSha = TestSha256.sha256Hex(generated);
        when(storage.sha256Hex("tmp.part")).thenReturn(expectedSha);
        when(storage.sha256Hex(anyString())).thenReturn(expectedSha);

        ExportJobContext ctx = new ExportJobContext();
        ctx.setTenantId("t1");
        ctx.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
        ctx.getAttributes().put(PipelineRuntimeKeys.EXPORT_FILE_FORMAT_TYPE, "JSON");

        var result = step.execute(ctx);

        assertThat(result.success()).isTrue();
        assertThat(ctx.getAttributes())
                .containsEntry(PipelineRuntimeKeys.EXPORT_STORE_COMMITTED, Boolean.TRUE)
                .containsEntry(PipelineRuntimeKeys.FILE_SIZE_BYTES, generatedSize);
        assertThat(Files.exists(generated)).isFalse();
        verify(storage).copyObject(eq("tmp.part"), anyString());
        verify(storage).removeObject("tmp.part");
    }

    @Test
    @DisplayName("模板要求加密时先生成密文再上传,上传后清理密文副本")
    void execute_encryptsBeforeUpload_whenTemplateRequiresEncryption() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        when(crypto.shouldEncrypt(any())).thenReturn(true);
        when(crypto.resolveKeyRef(any())).thenReturn("key-ref");
        doAnswer(invocation -> {
                    Files.copy(
                            invocation.getArgument(0, Path.class),
                            invocation.getArgument(1, Path.class),
                            StandardCopyOption.REPLACE_EXISTING);
                    return invocation.getArgument(1, Path.class);
                })
                .when(crypto)
                .encrypt(any(Path.class), any(Path.class), anyString());

        Path generated = Files.createTempFile("export-encrypted-", ".json");
        Files.writeString(generated, "{\"secret\":true}");
        String expectedSha = TestSha256.sha256Hex(generated);
        when(storage.writeObject(anyString(), any(Path.class), eq("application/octet-stream")))
                .thenReturn("encrypted.part");
        when(storage.sha256Hex(anyString())).thenReturn(expectedSha);

        ExportJobContext ctx = new ExportJobContext();
        ctx.setTenantId("t1");
        ctx.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
        ctx.getAttributes().put(PipelineRuntimeKeys.EXPORT_FILE_FORMAT_TYPE, "JSON");
        ctx.getAttributes()
                .put(
                        PipelineRuntimeKeys.TEMPLATE_CONFIG,
                        Map.of("content_encryption_enabled", true, "encryption_key_ref", "key-ref"));

        var result = new StoreStep(storage, crypto).execute(ctx);

        assertThat(result.success()).isTrue();
        assertThat(ctx.getAttributes()).containsEntry("contentEncryptionEnabled", true);
        verify(crypto).encrypt(eq(generated), any(Path.class), eq("key-ref"));
        ArgumentCaptor<Path> uploadedPath = ArgumentCaptor.forClass(Path.class);
        verify(storage).writeObject(anyString(), uploadedPath.capture(), eq("application/octet-stream"));
        assertThat(Files.exists(uploadedPath.getValue())).isFalse();
    }

    @Test
    @DisplayName("已登记产物重派时校验并复用原密文,不重新加密或覆盖对象")
    void execute_reusesRegisteredArtifactOnWholePipelineRetry() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        PlatformFileRecordRepository records = mock(PlatformFileRecordRepository.class);
        S3StorageProperties properties = new S3StorageProperties();
        properties.setBucket("exports");
        Path generated = Files.createTempFile("export-retry-", ".json");
        Files.writeString(generated, "regenerated output");
        String checksum = "a".repeat(64);
        when(records.loadFileRecordByStoragePath("tenant", "exports", "same-key.json"))
                .thenReturn(Map.of(
                        "checksum_value",
                        checksum,
                        "checksum_type",
                        "SHA-256",
                        "file_size_bytes",
                        123L,
                        "metadata_json",
                        Map.of("contentEncryptionEnabled", true, "encryptionKeyRef", "key-v1", "jobInstanceId", 101L)));
        when(storage.sha256Hex("same-key.json")).thenReturn(checksum);
        ExportJobContext context = new ExportJobContext();
        context.setTenantId("tenant");
        context.getAttributes().put(PipelineRuntimeKeys.JOB_INSTANCE_ID, 101L);
        context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
        context.getAttributes().put(PipelineRuntimeKeys.OBJECT_NAME, "same-key.json");
        context.getAttributes()
                .put(
                        PipelineRuntimeKeys.TEMPLATE_CONFIG,
                        Map.of("content_encryption_enabled", true, "encryption_key_ref", "key-v2"));

        var result = new StoreStep(storage, crypto, null, records, properties).execute(context);

        assertThat(result.success()).isTrue();
        assertThat(context.getAttributes())
                .containsEntry(PipelineRuntimeKeys.CHECKSUM_VALUE, checksum)
                .containsEntry(PipelineRuntimeKeys.FILE_SIZE_BYTES, 123L)
                .containsEntry("contentEncryptionEnabled", true)
                .containsEntry("encryptionKeyRef", "key-v1")
                .containsEntry(PipelineRuntimeKeys.EXPORT_STORE_COMMITTED, true);
        assertThat(generated).doesNotExist();
        verifyNoInteractions(crypto);
        verify(storage, never()).writeObject(anyString(), any(Path.class), anyString());
        verify(storage, never()).copyObject(anyString(), anyString());
    }

    @Test
    @DisplayName("已登记产物与存储对象摘要不符时拒绝覆盖并保留本地文件")
    void execute_rejectsRegisteredArtifactDriftWithoutOverwriting() throws Exception {
        S3ExportStorage storage = mock(S3ExportStorage.class);
        PlatformFileRecordRepository records = mock(PlatformFileRecordRepository.class);
        S3StorageProperties properties = new S3StorageProperties();
        properties.setBucket("exports");
        Path generated = Files.createTempFile("export-retry-drift-", ".json");
        Files.writeString(generated, "regenerated output");
        when(records.loadFileRecordByStoragePath("tenant", "exports", "same-key.json"))
                .thenReturn(Map.of(
                        "checksum_value",
                        "a".repeat(64),
                        "checksum_type",
                        "SHA-256",
                        "metadata_json",
                        Map.of("jobInstanceId", 101L)));
        when(storage.sha256Hex("same-key.json")).thenReturn("b".repeat(64));
        ExportJobContext context = new ExportJobContext();
        context.setTenantId("tenant");
        context.getAttributes().put(PipelineRuntimeKeys.JOB_INSTANCE_ID, 101L);
        context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
        context.getAttributes().put(PipelineRuntimeKeys.OBJECT_NAME, "same-key.json");

        var result = new StoreStep(storage, mock(BatchObjectCryptoService.class), null, records, properties)
                .execute(context);

        assertThat(result.success()).isFalse();
        assertThat(result.code()).isEqualTo("EXPORT_STORE_ARTIFACT_CONFLICT");
        assertThat(generated).exists();
        verify(storage, never()).writeObject(anyString(), any(Path.class), anyString());
        verify(storage, never()).copyObject(anyString(), anyString());
        Files.deleteIfExists(generated);
    }

    @Test
    @DisplayName("encrypt_type=PGP 时加密上传可被私钥解回明文，缺公钥时明确失败")
    // 测试密钥对生成使用 Bouncy Castle 1.86 兼容构造器。
    @SuppressWarnings("deprecation")
    void execute_encryptsWithOpenPgpAndRejectsMissingPublicKey() throws Exception {
        RSAKeyPairGenerator generator = new RSAKeyPairGenerator();
        generator.init(new RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), new SecureRandom(), 2048, 12));
        Date now = new Date();
        char[] passphrase = "export-pgp-pass".toCharArray();
        PGPKeyPair masterKey = new BcPGPKeyPair(PGPPublicKey.RSA_GENERAL, generator.generateKeyPair(), now);
        PGPKeyPair encryptSubKey = new BcPGPKeyPair(PGPPublicKey.RSA_ENCRYPT, generator.generateKeyPair(), now);
        PGPKeyRingGenerator ringGenerator = new PGPKeyRingGenerator(
                PGPSignature.POSITIVE_CERTIFICATION,
                masterKey,
                "export-test@example.com",
                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
                null,
                null,
                new BcPGPContentSignerBuilder(masterKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA256),
                new BcPBESecretKeyEncryptorBuilder(
                                PGPEncryptedData.AES_256,
                                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA256))
                        .build(passphrase));
        ringGenerator.addSubKey(encryptSubKey);

        ByteArrayOutputStream pubOut = new ByteArrayOutputStream();
        try (ArmoredOutputStream armored = new ArmoredOutputStream(pubOut)) {
            ringGenerator.generatePublicKeyRing().encode(armored);
        }
        String publicKey = pubOut.toString(StandardCharsets.UTF_8);

        ByteArrayOutputStream secOut = new ByteArrayOutputStream();
        try (ArmoredOutputStream armored = new ArmoredOutputStream(secOut)) {
            ringGenerator.generateSecretKeyRing().encode(armored);
        }
        String privateKey = secOut.toString(StandardCharsets.UTF_8);

        S3ExportStorage storage = mock(S3ExportStorage.class);
        BatchObjectCryptoService crypto = mock(BatchObjectCryptoService.class);
        when(crypto.resolveKeyRef(any())).thenReturn("pgp-key-1");
        Path generated = Files.createTempFile("export-pgp-", ".csv");
        byte[] plaintext = "id,amount\n1,42.50\n".getBytes(StandardCharsets.UTF_8);
        Files.write(generated, plaintext);

        AtomicReference<byte[]> uploadedBytes = new AtomicReference<>();
        AtomicReference<String> uploadedSha = new AtomicReference<>();
        doAnswer(invocation -> {
                    Path file = invocation.getArgument(1);
                    uploadedBytes.set(Files.readAllBytes(file));
                    uploadedSha.set(TestSha256.sha256Hex(file));
                    return "tmp.part";
                })
                .when(storage)
                .writeObject(anyString(), any(Path.class), anyString());
        when(storage.sha256Hex(anyString())).thenAnswer(inv -> uploadedSha.get());

        ExportJobContext context = new ExportJobContext();
        context.setTenantId("tenant");
        context.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, generated.toString());
        context.getAttributes().put(PipelineRuntimeKeys.OBJECT_NAME, "out.csv.pgp");
        context.getAttributes().put("pgpArmor", Boolean.TRUE);
        context.getAttributes()
                .put(PipelineRuntimeKeys.TEMPLATE_CONFIG, Map.of("encrypt_type", "PGP", "pgp_public_key", publicKey));

        var ok = new StoreStep(storage, crypto).execute(context);

        assertThat(ok.success()).isTrue();
        assertThat(context.getAttributes())
                .containsEntry("contentEncryptionEnabled", Boolean.TRUE)
                .containsEntry("encryptionObjectVersion", "OPENPGP")
                .containsEntry("encryptionKeyRef", "pgp-key-1");
        assertThat(OpenPgpCryptoSupport.decrypt(uploadedBytes.get(), privateKey, passphrase))
                .isEqualTo(plaintext);

        Path missingKeyFile = Files.createTempFile("export-pgp-missing-", ".csv");
        Files.write(missingKeyFile, plaintext);
        ExportJobContext missingKeyCtx = new ExportJobContext();
        missingKeyCtx.setTenantId("tenant");
        missingKeyCtx.getAttributes().put(PipelineRuntimeKeys.GENERATED_FILE_PATH, missingKeyFile.toString());
        missingKeyCtx.getAttributes().put(PipelineRuntimeKeys.OBJECT_NAME, "out-missing.csv.pgp");
        missingKeyCtx.getAttributes().put("encryptType", "PGP");

        var fail = new StoreStep(storage, crypto, null, null, new S3StorageProperties()).execute(missingKeyCtx);
        assertThat(fail.success()).isFalse();
        Files.deleteIfExists(missingKeyFile);
    }

    /** 本地辅助方法，用于避免在测试中重复 StoreStep 的 sha256 计算逻辑。 */
    private static final class TestSha256 {
        private TestSha256() {}

        static String sha256Hex(Path path) throws Exception {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (var inputStream = Files.newInputStream(path)) {
                int read;
                while ((read = inputStream.read(buffer)) >= 0) {
                    if (read > 0) {
                        messageDigest.update(buffer, 0, read);
                    }
                }
            }
            byte[] digest = messageDigest.digest();
            StringBuilder builder = new StringBuilder();
            for (byte item : digest) {
                builder.append(String.format("%02x", item));
            }
            return builder.toString();
        }
    }
}
