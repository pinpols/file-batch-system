package io.github.pinpols.batch.worker.imports.preprocess;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.security.CryptoAlgorithms;
import io.github.pinpols.batch.common.security.OpenPgpCryptoSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.EncodingUtils;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.worker.imports.config.WorkerImportPayloadProperties;
import io.github.pinpols.batch.worker.imports.domain.ImportPayload;

/**
 * 有序二进制预处理管道（无状态工具类）：对原始文件字节按步骤顺序依次执行解压、解密、摘要校验和字符集转码。
 *
 * <p><b>步骤解析规则</b>：优先使用模板配置中的 {@code preprocess_pipeline}（JSON 数组）； 不存在时根据 {@code
 * compress_type}（ZIP / GZIP）和 {@code encrypt_type}（AES）隐式推导步骤。 其他加密类型在隐式模式下抛出 {@code
 * IMPORT_PREPROCESS_ENCRYPT_UNSUPPORTED}。
 *
 * <p><b>支持步骤类型</b>：
 *
 * <ul>
 *   <li>{@code UNZIP} — 解 ZIP，支持 {@code entryName} 指定条目
 *   <li>{@code GUNZIP} — 解 GZIP
 *   <li>{@code UNTAR} — 解 tar 容器，支持 {@code entryName} 指定条目（缺省取首个普通文件条目）
 *   <li>{@code UNTAR_GZ} — 解 tar.gz / tgz（先 GUNZIP 再 UNTAR），同样支持 {@code entryName}
 *   <li>{@code AES_GCM_DECRYPT} — AES/GCM/NoPadding 解密，需提供 {@code aesKeyBase64} / {@code
 *       aesIvBase64}
 *   <li>{@code VERIFY_DIGEST} — SHA-256 摘要校验，期望值来自步骤配置或 {@link ImportPayload#checksumValue()}
 *   <li>{@code VERIFY_RSA_SHA256} — RSA 签名验证，需提供 PEM 公钥和 Base64 签名
 *   <li>{@code CHARSET_TRANSCODE} — 字节编码转换（{@code fromCharset} / {@code toCharset}）
 * </ul>
 *
 * <p>{@code bypassMode=true} 时跳过 AES 解密、摘要校验和 RSA 验签，便于测试环境无密钥运行。
 */
@SuppressWarnings("java:S2259")
public final class ImportPreprocessPipeline {

    // ── duplicate literal constants ─────────────────────────────────────────
    private static final String KEY_TYPE = "type";
    private static final String POLICY_NONE = "NONE";
    private static final String EMPTY = "";

    private static final ObjectMapper DEFAULT_OBJECT_MAPPER = JsonUtils.newDefaultMapper();

    /**
     * 隐式步骤推导表：{@code compress_type} / {@code encrypt_type} 的 UPPERCASE 值 → 对应 preprocess step。
     * 扩展新的压缩/加密算法时，在表里新增一行即可，避免散落的 if-else。 {@code encrypt_type=NONE} 视为无加密，在调用端直接跳过；其他未注册的加密类型在非
     * bypass 模式下拒收。
     */
    private static final Map<String, String> IMPLICIT_COMPRESS_STEPS = Map.of(
            "ZIP", ImportPreprocessStepTypes.UNZIP,
            "GZIP", ImportPreprocessStepTypes.GUNZIP,
            "TAR", ImportPreprocessStepTypes.UNTAR,
            "TAR_GZ", ImportPreprocessStepTypes.UNTAR_GZ,
            "TGZ", ImportPreprocessStepTypes.UNTAR_GZ);

    private static final Map<String, String> IMPLICIT_ENCRYPT_STEPS = Map.of(
            CryptoAlgorithms.AES, ImportPreprocessStepTypes.AES_GCM_DECRYPT,
            CryptoAlgorithms.PGP, ImportPreprocessStepTypes.PGP_DECRYPT);

    private ImportPreprocessPipeline() {}

    public static byte[] run(byte[] input, ImportPayload payload, Map<String, Object> template) {
        return run(input, payload, template, false);
    }

    public static byte[] run(byte[] input, ImportPayload payload, Map<String, Object> template, boolean bypassMode) {
        return run(input, payload, template, bypassMode, new WorkerImportPayloadProperties(), DEFAULT_OBJECT_MAPPER);
    }

    public static byte[] run(
            byte[] input,
            ImportPayload payload,
            Map<String, Object> template,
            boolean bypassMode,
            WorkerImportPayloadProperties properties) {
        return run(input, payload, template, bypassMode, properties, DEFAULT_OBJECT_MAPPER);
    }

    public static byte[] run(
            byte[] input,
            ImportPayload payload,
            Map<String, Object> template,
            boolean bypassMode,
            WorkerImportPayloadProperties properties,
            ObjectMapper objectMapper) {
        try {
            if (input == null) {
                input = new byte[0];
            }
            List<Map<String, Object>> steps = resolveSteps(template, bypassMode, objectMapper);
            byte[] current = input;
            boolean hasExplicitDigestStep = steps.stream()
                    .map(step -> stringProp(step, KEY_TYPE))
                    .anyMatch(ImportPreprocessStepTypes.VERIFY_DIGEST::equalsIgnoreCase);
            if (!bypassMode && !hasExplicitDigestStep) {
                // 隐式 checksum 来自 file_record/.chk，语义固定为“入站原始对象字节”完整性校验。
                // 若业务需要在解压/解密/转码之后校验，请在 preprocess_pipeline 中显式放置 VERIFY_DIGEST。
                verifyImplicitChecksum(current, payload, template);
            }
            PreprocessStepContext stepContext = new PreprocessStepContext(payload, template, bypassMode, properties);
            for (Map<String, Object> step : steps) {
                String type = trimToNull(stringProp(step, KEY_TYPE));
                if (type == null) {
                    continue;
                }
                current = applyStep(current, type, step, stepContext);
            }
            return current;
        } catch (ImportPreprocessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ImportPreprocessException("IMPORT_PREPROCESS_FAILED", ex.getMessage(), ex);
        }
    }

    /**
     * 一次预处理运行中不随步骤变化的载荷、模板、bypass 与解压上限。当前字节和步骤配置仍按步传入。
     */
    private record PreprocessStepContext(
            ImportPayload payload,
            Map<String, Object> template,
            boolean bypassMode,
            WorkerImportPayloadProperties properties) {}

    /** 执行单个预处理步骤并返回新的字节内容；bypass 模式下解密与校验类步骤原样透传。 */
    private static byte[] applyStep(
            byte[] current, String type, Map<String, Object> step, PreprocessStepContext context)
            throws GeneralSecurityException {
        ImportPayload payload = context.payload();
        Map<String, Object> template = context.template();
        boolean bypassMode = context.bypassMode();
        WorkerImportPayloadProperties properties = context.properties();
        switch (type.toUpperCase(Locale.ROOT)) {
            case ImportPreprocessStepTypes.UNZIP -> {
                return unzip(current, step, payload, properties);
            }
            case ImportPreprocessStepTypes.GUNZIP -> {
                return gunzip(current, properties);
            }
            case ImportPreprocessStepTypes.UNTAR -> {
                return untar(current, step, payload, properties);
            }
            case ImportPreprocessStepTypes.UNTAR_GZ -> {
                return untar(gunzip(current, properties), step, payload, properties);
            }
            case ImportPreprocessStepTypes.AES_GCM_DECRYPT -> {
                return bypassMode ? current : aesGcmDecrypt(current, step, payload);
            }
            case ImportPreprocessStepTypes.PGP_DECRYPT -> {
                return bypassMode ? current : pgpDecrypt(current, step, payload);
            }
            case ImportPreprocessStepTypes.VERIFY_DIGEST -> {
                if (!bypassMode) {
                    verifyDigest(current, step, payload, template);
                }
                return current;
            }
            case ImportPreprocessStepTypes.VERIFY_RSA_SHA256 -> {
                if (!bypassMode) {
                    verifyRsaSha256(current, step, payload);
                }
                return current;
            }
            case ImportPreprocessStepTypes.CHARSET_TRANSCODE -> {
                return charsetTranscode(current, step);
            }
            default ->
                throw new ImportPreprocessException(
                        "IMPORT_PREPROCESS_UNKNOWN_STEP", "unknown preprocess step type: " + type);
        }
    }

    private static List<Map<String, Object>> resolveSteps(
            Map<String, Object> template, boolean bypassMode, ObjectMapper objectMapper) {
        Object raw = template == null ? null : template.get("preprocess_pipeline");
        if (raw != null) {
            List<Map<String, Object>> parsed = parsePipeline(raw, objectMapper);
            if (!parsed.isEmpty()) {
                return parsed;
            }
        }
        List<Map<String, Object>> implicit = new ArrayList<>();
        appendImplicitStep(implicit, IMPLICIT_COMPRESS_STEPS, stringProp(template, "compress_type"));
        String enc = stringProp(template, "encrypt_type");
        boolean implicitEncryptStepIsUnsupported = !appendImplicitStep(implicit, IMPLICIT_ENCRYPT_STEPS, enc)
                && EmptyValues.hasText(enc)
                && !POLICY_NONE.equalsIgnoreCase(enc)
                && !bypassMode;
        if (implicitEncryptStepIsUnsupported) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_ENCRYPT_UNSUPPORTED",
                    "encrypt_type " + enc + " is not supported in implicit mode; use preprocess_pipeline or NONE");
        }
        return implicit;
    }

    /** 按查表结果追加隐式 step；命中返回 true，未命中（含空值）返回 false 交由调用方决定是否报错。 */
    private static boolean appendImplicitStep(
            List<Map<String, Object>> implicit, Map<String, String> lookup, String rawType) {
        if (!EmptyValues.hasText(rawType)) {
            return false;
        }
        String normalizedType = trimToNull(rawType);
        if (normalizedType == null) {
            return false;
        }
        String stepType = lookup.get(normalizedType.toUpperCase(Locale.ROOT));
        if (stepType == null) {
            return false;
        }
        Map<String, Object> stepAttributes = Map.of(KEY_TYPE, stepType);
        Map<String, Object> mutableStepAttributes = new LinkedHashMap<>(stepAttributes);
        implicit.add(mutableStepAttributes);
        return true;
    }

    private static List<Map<String, Object>> parsePipeline(Object raw, ObjectMapper objectMapper) {
        if (raw instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                    out.add(copy);
                }
            }
            return out;
        }
        if (raw instanceof String text && EmptyValues.hasText(text)) {
            try {
                return objectMapper.readValue(text, new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception ex) {
                throw new ImportPreprocessException(
                        "IMPORT_PREPROCESS_PIPELINE_JSON", "invalid preprocess_pipeline json", ex);
            }
        }
        return List.of();
    }

    private static byte[] unzip(
            byte[] input, Map<String, Object> step, ImportPayload payload, WorkerImportPayloadProperties properties) {
        String entryName = stringProp(step, "entryName");
        if (!EmptyValues.hasText(entryName) && payload != null) {
            Map<String, Object> payloadMetadata = payload.metadata();
            if (payloadMetadata != null) {
                Object metadataEntryName = payloadMetadata.get("zipEntryName");
                boolean hasMetadataEntryName =
                        metadataEntryName != null && EmptyValues.hasText(String.valueOf(metadataEntryName));
                if (hasMetadataEntryName) {
                    entryName = String.valueOf(metadataEntryName);
                }
            }
        }
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(input))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                if (EmptyValues.isNotBlank(entryName) && !entryName.equals(entry.getName())) {
                    continue;
                }
                return boundedReadAll(zis, input.length, "UNZIP", properties);
            }
        } catch (IOException ex) {
            throw new ImportPreprocessException("IMPORT_PREPROCESS_UNZIP_FAILED", ex.getMessage(), ex);
        }
        throw new ImportPreprocessException("IMPORT_PREPROCESS_UNZIP_EMPTY", "zip archive has no usable entry");
    }

    private static byte[] gunzip(byte[] input, WorkerImportPayloadProperties properties) {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(input))) {
            return boundedReadAll(gis, input.length, "GUNZIP", properties);
        } catch (IOException ex) {
            throw new ImportPreprocessException("IMPORT_PREPROCESS_GUNZIP_FAILED", ex.getMessage(), ex);
        }
    }

    /** 解 tar:取 entryName 指定条目,缺省首个普通文件;复用 boundedReadAll 防失败弹。 */
    private static byte[] untar(
            byte[] input, Map<String, Object> step, ImportPayload payload, WorkerImportPayloadProperties properties) {
        String entryName = stringProp(step, "entryName");
        if (!EmptyValues.hasText(entryName) && payload != null) {
            Map<String, Object> payloadMetadata = payload.metadata();
            if (payloadMetadata != null) {
                Object metadataEntryName = payloadMetadata.get("tarEntryName");
                boolean hasMetadataEntryName =
                        metadataEntryName != null && EmptyValues.hasText(String.valueOf(metadataEntryName));
                if (hasMetadataEntryName) {
                    entryName = String.valueOf(metadataEntryName);
                }
            }
        }
        try (TarArchiveInputStream tis = new TarArchiveInputStream(new ByteArrayInputStream(input))) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                if (entry.isDirectory() || !entry.isFile()) {
                    continue;
                }
                if (EmptyValues.hasText(entryName) && !entryName.equals(entry.getName())) {
                    continue;
                }
                return boundedReadAll(tis, input.length, "UNTAR", properties);
            }
        } catch (IOException ex) {
            throw new ImportPreprocessException("IMPORT_PREPROCESS_UNTAR_FAILED", ex.getMessage(), ex);
        }
        throw new ImportPreprocessException("IMPORT_PREPROCESS_UNTAR_EMPTY", "tar archive has no usable entry");
    }

    // ── 解压尺寸闸（防 zip bomb / 压缩失败弹）────────────────────────────────
    // 解压后字节同时受两个上限制约，取最小值：
    //   1) 绝对上限 batch.worker.import.max-decompress-bytes（默认 256 MiB，防单文件过大拖死堆）
    //   2) 相对输入的膨胀倍数 batch.worker.import.max-decompress-ratio（默认 50x，典型文本压缩 3-10x）
    // 超过即抛 IMPORT_PREPROCESS_DECOMPRESS_TOO_LARGE，文件拒收而不是静默耗尽堆内存。
    //
    // 2026-05-03 ⚠1: 默认从 1 GiB 下调到 256 MiB. 之前 1 GiB × 6 并发 task = 6 GiB 堆压, 真实业务大文件
    // 需要更大上限可通过 Spring 配置或环境变量显式提高。
    private static byte[] boundedReadAll(
            InputStream in, int inputLen, String stepLabel, WorkerImportPayloadProperties properties)
            throws IOException {
        long capRatio = (long) Math.max(inputLen, 1) * properties.getMaxDecompressRatio();
        long cap = Math.min(properties.getMaxDecompressBytes(), capRatio);
        int initialBufferCapacity = Math.min(inputLen * 4, 1024 * 1024);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(initialBufferCapacity);
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > cap) {
                throw new ImportPreprocessException(
                        "IMPORT_PREPROCESS_DECOMPRESS_TOO_LARGE",
                        stepLabel
                                + " output "
                                + total
                                + " bytes exceeds cap "
                                + cap
                                + " (input="
                                + inputLen
                                + ", ratio="
                                + properties.getMaxDecompressRatio()
                                + ", absMax="
                                + properties.getMaxDecompressBytes()
                                + ")");
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static byte[] aesGcmDecrypt(byte[] input, Map<String, Object> step, ImportPayload payload)
            throws GeneralSecurityException {
        Map<String, Object> meta = payload != null ? payload.metadata() : Map.of();
        String keyB64 = firstNonBlank(stringProp(step, "aesKeyBase64"), metaString(meta, "decryptAesKeyBase64"));
        String ivB64 = firstNonBlank(stringProp(step, "aesIvBase64"), metaString(meta, "decryptAesIvBase64"));
        if (keyB64 == null || ivB64 == null) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_AES_KEY_MISSING",
                    "AES_GCM_DECRYPT requires aesKeyBase64 and aesIvBase64 on the step or metadata"
                            + " decryptAesKeyBase64 / decryptAesIvBase64");
        }
        byte[] keyBytes = Base64.getDecoder().decode(keyB64);
        byte[] ivBytes = Base64.getDecoder().decode(ivB64);
        Cipher cipher = Cipher.getInstance(CryptoAlgorithms.AES_GCM_NO_PADDING);
        cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(keyBytes, CryptoAlgorithms.AES),
                new GCMParameterSpec(128, ivBytes));
        return cipher.doFinal(input);
    }

    private static byte[] pgpDecrypt(byte[] input, Map<String, Object> step, ImportPayload payload) {
        Map<String, Object> meta = payload == null ? null : payload.metadata();
        String privateKey = firstNonBlank(stringProp(step, "pgpPrivateKey"), metaString(meta, "decryptPgpPrivateKey"));
        if (privateKey == null) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_PGP_KEY_MISSING",
                    "PGP_DECRYPT requires pgpPrivateKey on the step or metadata decryptPgpPrivateKey");
        }
        String passphrase = firstNonBlank(stringProp(step, "pgpPassphrase"), metaString(meta, "decryptPgpPassphrase"));
        try {
            return OpenPgpCryptoSupport.decrypt(
                    input, privateKey, passphrase == null ? null : passphrase.toCharArray());
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw new ImportPreprocessException("IMPORT_PREPROCESS_PGP_FAILED", ex.getMessage(), ex);
        }
    }

    private static void verifyDigest(
            byte[] input, Map<String, Object> step, ImportPayload payload, Map<String, Object> template)
            throws NoSuchAlgorithmException {
        String stepAlgorithm = stringProp(step, "algorithm");
        String templateAlgorithm = digestAlgorithm(template, payload);
        String selectedAlgorithm = firstNonBlank(stepAlgorithm, templateAlgorithm);
        String algorithm = normalizeDigestName(selectedAlgorithm);
        if (POLICY_NONE.equalsIgnoreCase(algorithm)) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_DIGEST_ALGORITHM_MISSING", "VERIFY_DIGEST requires a concrete digest algorithm");
        }
        String expected = firstNonBlank(stringProp(step, "expectedHex"), checksumExpected(payload));
        if (expected == null) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_DIGEST_EXPECTED_MISSING",
                    "VERIFY_DIGEST requires expectedHex or ImportPayload.checksumValue");
        }
        MessageDigest digest = messageDigestForFileIntegrity(algorithm);
        byte[] hash = digest.digest(input);
        String actual = HexFormat.of().formatHex(hash);
        if (!actual.equalsIgnoreCase(expected.replace(" ", EMPTY))) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_DIGEST_MISMATCH", "digest mismatch for " + algorithm);
        }
    }

    private static void verifyImplicitChecksum(byte[] input, ImportPayload payload, Map<String, Object> template)
            throws NoSuchAlgorithmException {
        String algorithm = digestAlgorithm(template, payload);
        if (POLICY_NONE.equalsIgnoreCase(algorithm)) {
            return;
        }
        String expected = checksumExpected(payload);
        expected = trimToNull(expected);
        if (expected == null) {
            return;
        }
        MessageDigest digest = messageDigestForFileIntegrity(algorithm);
        byte[] hash = digest.digest(input);
        String actual = HexFormat.of().formatHex(hash);
        if (!actual.equalsIgnoreCase(expected.replace(" ", EMPTY))) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_CHECKSUM_MISMATCH", "checksum mismatch for " + algorithm);
        }
    }

    private static String digestAlgorithm(Map<String, Object> template, ImportPayload payload) {
        String payloadChecksumType = payload == null ? null : payload.checksumType();
        if (EmptyValues.hasText(payloadChecksumType) && !POLICY_NONE.equalsIgnoreCase(payloadChecksumType)) {
            return normalizeDigestName(payloadChecksumType);
        }
        String fromTemplate = stringProp(template, "checksum_type");
        if (EmptyValues.hasText(fromTemplate) && !POLICY_NONE.equalsIgnoreCase(fromTemplate)) {
            return normalizeDigestName(fromTemplate);
        }
        return POLICY_NONE;
    }

    private static String normalizeDigestName(String raw) {
        raw = trimToNull(raw);
        if (raw == null) {
            return POLICY_NONE;
        }
        String upper = raw.toUpperCase(Locale.ROOT);
        if (CryptoAlgorithms.SHA_256.equals(upper) || CryptoAlgorithms.SHA_256_COMPACT.equals(upper)) {
            return CryptoAlgorithms.SHA_256;
        }
        return upper;
    }

    private static MessageDigest messageDigestForFileIntegrity(String algorithm) throws NoSuchAlgorithmException {
        if (CryptoAlgorithms.SHA_256.equals(algorithm)) {
            return MessageDigest.getInstance(CryptoAlgorithms.SHA_256);
        }
        throw new ImportPreprocessException(
                "IMPORT_PREPROCESS_DIGEST_ALGORITHM_UNSUPPORTED", "unsupported digest algorithm " + algorithm);
    }

    private static String checksumExpected(ImportPayload payload) {
        if (payload == null || !EmptyValues.hasText(payload.checksumValue())) {
            return null;
        }
        return payload.checksumValue().trim();
    }

    private static void verifyRsaSha256(byte[] input, Map<String, Object> step, ImportPayload payload)
            throws GeneralSecurityException, SignatureException {
        String pem = stringProp(step, "publicKeyPem");
        String stepSignature = stringProp(step, "signatureBase64");
        Map<String, Object> payloadMetadata = payload == null ? Map.of() : payload.metadata();
        String metadataSignature = metaString(payloadMetadata, "signatureBase64");
        String signatureB64 = firstNonBlank(stepSignature, metadataSignature);
        pem = trimToNull(pem);
        if (pem == null || signatureB64 == null) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_RSA_CONFIG_MISSING",
                    "VERIFY_RSA_SHA256 requires publicKeyPem and signatureBase64 (step or"
                            + " metadata.signatureBase64)");
        }
        PublicKey publicKey = readPublicKeyFromPem(pem);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(publicKey);
        signature.update(input);
        byte[] signBytes = Base64.getDecoder().decode(signatureB64);
        if (!signature.verify(signBytes)) {
            throw new ImportPreprocessException(
                    "IMPORT_PREPROCESS_RSA_VERIFY_FAILED", "RSA signature verification failed");
        }
    }

    private static PublicKey readPublicKeyFromPem(String pem) throws GeneralSecurityException {
        String stripped = pem.replace("-----BEGIN PUBLIC KEY-----", EMPTY)
                .replace("-----END PUBLIC KEY-----", EMPTY)
                .replaceAll("\\s", EMPTY);
        byte[] decoded = Base64.getDecoder().decode(stripped);
        X509EncodedKeySpec spec = new X509EncodedKeySpec(decoded);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        PublicKey publicKey = keyFactory.generatePublic(spec);
        return publicKey;
    }

    /**
     * A-3.13：CHARSET_TRANSCODE 输出大小硬上限。GBK/GB18030 → UTF-8 时字节可能膨胀到 2-3×， 无上限就能让上游构造一个接近 OOM 阈值的输入把整个
     * worker 拖死。
     *
     * <p>默认 = {@code max(inputLen × 2 + 1MB, 16MB)}；模板可通过 step.{@code outputSizeCap} 覆盖。超限抛 {@link
     * IllegalArgumentException}，由 ReceiveStep / PreprocessStep 的 catch 回退 落
     * file_record.reason_message。
     */
    private static final long CHARSET_TRANSCODE_MIN_CAP_BYTES = 16L * 1024L * 1024L;

    /** 转码输出上限在输入两倍之外额外预留的字节数（1 MiB）。 */
    private static final long CHARSET_TRANSCODE_HEADROOM_BYTES = 1_048_576L;

    private static byte[] charsetTranscode(byte[] input, Map<String, Object> step) {
        String from = firstNonBlank(stringProp(step, "fromCharset"), EncodingUtils.UTF_8);
        String to = firstNonBlank(stringProp(step, "toCharset"), EncodingUtils.UTF_8);
        Charset fromCs = EncodingUtils.resolve(from);
        Charset toCs = EncodingUtils.resolve(to);
        // UTF-8 源常带 BOM（Windows Excel "CSV UTF-8"）；BOM 是文件格式标记而非业务内容，
        // 转码前统一剥掉，避免它被当字段内容转进目标编码（例如 UTF-8 BOM → GBK 变成三个乱码字符）。
        if (StandardCharsets.UTF_8.equals(fromCs)) {
            input = EncodingUtils.stripUtf8Bom(input);
        }
        long computedCap =
                Math.max(input.length * 2L + CHARSET_TRANSCODE_HEADROOM_BYTES, CHARSET_TRANSCODE_MIN_CAP_BYTES);
        long cap = parseLong(stringProp(step, "outputSizeCap"), computedCap);
        // ⚠3 (2026-05-03): 之前 new String(input, fromCs) 把整个文件物化为 UTF-16 String, 100 MB 输入 = 200 MB
        // 中间堆峰 (input byte[] + UTF-16 String) + 100 MB 输出 byte[] = 总 300 MB+ 峰值. 现在改 reader/writer
        // chunk 转码, 中间 buffer 仅 8 KiB; 输出 BAOS 同时检 cap 触发即抛, 不让超量数据继续累积.
        int initialBufferCapacity = Math.min(input.length, 1 << 16);
        ByteArrayOutputStream out = new ByteArrayOutputStream(initialBufferCapacity);
        try (Reader reader = new InputStreamReader(new ByteArrayInputStream(input), fromCs);
                Writer writer = new OutputStreamWriter(out, toCs)) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) > 0) {
                writer.write(buf, 0, n);
                // 中途即检查 cap, 避免超量字节先被 transcode 出来再超过上限
                if (out.size() > cap) {
                    throw new IllegalArgumentException("CHARSET_TRANSCODE output exceeds cap: inputBytes="
                            + input.length
                            + ", outputBytes>="
                            + out.size()
                            + ", cap="
                            + cap
                            + " (from="
                            + fromCs
                            + ", to="
                            + toCs
                            + ")");
                }
            }
            writer.flush();
        } catch (IOException ex) {
            throw new IllegalArgumentException(
                    "CHARSET_TRANSCODE failed: " + ex.getMessage() + " (from=" + fromCs + ", to=" + toCs + ")", ex);
        }
        return out.toByteArray();
    }

    private static long parseLong(String raw, long fallback) {
        raw = trimToNull(raw);
        if (raw == null) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(raw);
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException ignored) {
            SwallowedExceptionLogger.info(ImportPreprocessPipeline.class, "catch:NumberFormatException", ignored);

            return fallback;
        }
    }

    private static String stringProp(Map<String, Object> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String metaString(Map<String, Object> meta, String key) {
        if (meta == null) {
            return null;
        }
        Object v = meta.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static String firstNonBlank(String a, String b) {
        String normalized = trimToNull(a);
        if (normalized != null) {
            return normalized;
        }
        normalized = trimToNull(b);
        if (normalized != null) {
            return normalized;
        }
        return null;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return EmptyValues.isEmpty(trimmed) ? null : trimmed;
    }
}
