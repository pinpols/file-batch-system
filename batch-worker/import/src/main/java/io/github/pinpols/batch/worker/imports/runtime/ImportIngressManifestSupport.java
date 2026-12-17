package io.github.pinpols.batch.worker.imports.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.enums.FileTemplateFormat;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.imports.config.ImportScannerProperties;
import io.github.pinpols.batch.worker.imports.runtime.ImportIngressScanRepository.Lease;

/**
 * 导入入口扫描器的清单读取、校验和验证、业务日与文件格式解析协作者。
 *
 * <p>从 {@link ImportIngressScanner} 拆离清单与校验和纯逻辑，保持主扫描器聚焦于租约感知与页级扫描状态机。
 */
@Slf4j
final class ImportIngressManifestSupport {

    private final ImportScannerProperties scannerProperties;
    private final S3StorageProperties s3StorageProperties;
    private final BatchObjectStore objectStore;
    private final ObjectMapper objectMapper;
    private final ImportIngressScanRepository scanRepository;
    private final long maxManifestBytes;

    ImportIngressManifestSupport(
            ImportScannerProperties scannerProperties,
            S3StorageProperties s3StorageProperties,
            BatchObjectStore objectStore,
            ObjectMapper objectMapper,
            ImportIngressScanRepository scanRepository,
            long maxManifestBytes) {
        this.scannerProperties = scannerProperties;
        this.s3StorageProperties = s3StorageProperties;
        this.objectStore = objectStore;
        this.objectMapper = objectMapper;
        this.scanRepository = scanRepository;
        this.maxManifestBytes = maxManifestBytes;
    }

    LocalDate resolveScannerBizDate(String objectName) {
        LocalDate fileNameBizDate = parseBizDateFromObjectName(objectName);
        if (fileNameBizDate != null) {
            return fileNameBizDate;
        }
        String defaultBizDate = scannerProperties.getDefaultBizDate();
        if (!EmptyValues.hasText(defaultBizDate)) {
            log.warn(
                    "import ingress scanner skipped object without bizDatePattern match and no"
                            + " defaultBizDate: objectName={}, bizDatePattern={}",
                    objectName,
                    scannerProperties.getBizDatePattern());
            return null;
        }
        try {
            return LocalDate.parse(defaultBizDate.trim());
        } catch (DateTimeParseException invalid) {
            SwallowedExceptionLogger.warn(ImportIngressManifestSupport.class, "catch:Exception", invalid);
            log.warn(
                    "import ingress scanner skipped object with invalid defaultBizDate: objectName={},"
                            + " defaultBizDate={}",
                    objectName,
                    defaultBizDate);
            return null;
        }
    }

    private LocalDate parseBizDateFromObjectName(String objectName) {
        String pattern = scannerProperties.getBizDatePattern();
        if (!EmptyValues.hasText(pattern) || objectName == null) {
            return null;
        }
        try {
            Matcher matcher = Pattern.compile(pattern.trim()).matcher(objectName);
            if (!matcher.find()) {
                return null;
            }
            String token = extractBizDateToken(matcher);
            if (EmptyValues.isBlank(token)) {
                return null;
            }
            return LocalDate.parse(token, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (PatternSyntaxException invalidPattern) {
            SwallowedExceptionLogger.warn(
                    ImportIngressManifestSupport.class, "catch:PatternSyntaxException", invalidPattern);
            log.warn(
                    "import ingress scanner bizDatePattern is not valid regex: pattern={}, objectName={}",
                    pattern,
                    objectName);
            return null;
        } catch (DateTimeParseException invalid) {
            SwallowedExceptionLogger.warn(ImportIngressManifestSupport.class, "catch:Exception", invalid);
            log.warn(
                    "import ingress scanner failed to parse bizDate from objectName: pattern={}, objectName={}",
                    pattern,
                    objectName);
            return null;
        }
    }

    private static String extractBizDateToken(Matcher matcher) {
        try {
            String named = matcher.group("bizDate");
            if (named != null) {
                return named;
            }
        } catch (IllegalArgumentException namedGroupAbsent) {
            SwallowedExceptionLogger.info(
                    ImportIngressManifestSupport.class, "catch:IllegalArgumentException", namedGroupAbsent);
        }
        return matcher.groupCount() >= 1 ? matcher.group(1) : matcher.group();
    }

    /** 标记名:APPEND_FULL_NAME=全名+后缀;REPLACE_EXTENSION=去末段扩展名+后缀。 */
    String resolveDoneMarker(String objectName) {
        String suffix = scannerProperties.getDoneFileSuffix();
        if (!"REPLACE_EXTENSION".equalsIgnoreCase(scannerProperties.getDoneFileNaming())) {
            return objectName + suffix;
        }
        int dotIndex = objectName.lastIndexOf('.');
        if (dotIndex > objectName.lastIndexOf('/')) {
            return objectName.substring(0, dotIndex) + suffix;
        }
        return objectName + suffix;
    }

    /** 读 .chk JSON manifest 并验证原始对象字节;失败/不符返回 null。 */
    SidecarManifest readAndVerifyManifest(String markerName, String objectName, long size, Lease lease) {
        try (InputStream in = objectStore.get(s3StorageProperties.getBucket(), markerName)) {
            byte[] bytes = in.readNBytes((int) maxManifestBytes + 1);
            if (bytes.length > maxManifestBytes) {
                log.warn("sidecar manifest too large, skip register: marker={}", markerName);
                return null;
            }
            SidecarManifest manifest = objectMapper.readValue(bytes, SidecarManifest.class);
            if (!isSupportedManifest(manifest, objectName)) {
                log.warn("sidecar manifest fields invalid, skip register: marker={}", markerName);
                return null;
            }
            if (manifest.sizeBytes() != size) {
                log.warn(
                        "manifest size mismatch, skip register: object={}, manifestSize={}, actualSize={}",
                        objectName,
                        manifest.sizeBytes(),
                        size);
                return null;
            }
            if (!verifyObjectChecksum(objectName, size, manifest.checksumValue(), lease)) {
                log.warn("manifest checksum mismatch, skip register: object={}", objectName);
                return null;
            }
            return manifest;
        } catch (Exception ex) {
            log.warn(
                    "failed to read/parse sidecar manifest, skip register: marker={}, error={}",
                    markerName,
                    SwallowedExceptionLogger.summary(ex));
            return null;
        }
    }

    private static boolean isSupportedManifest(SidecarManifest manifest, String objectName) {
        if (manifest == null || !"file-sidecar-manifest-v1".equals(manifest.schemaVersion())) {
            return false;
        }
        if (!baseName(objectName).equals(manifest.fileName())) {
            return false;
        }
        if (manifest.sizeBytes() == null || manifest.sizeBytes() < 0) {
            return false;
        }
        if (!EmptyValues.hasText(manifest.checksumType()) || !EmptyValues.hasText(manifest.checksumValue())) {
            return false;
        }
        Set<String> supportedChecksumTypes = Set.of("SHA-256", "SHA256");
        if (!supportedChecksumTypes.contains(manifest.checksumType().trim().toUpperCase(Locale.ROOT))) {
            return false;
        }
        String checksumScope = EmptyValues.hasText(manifest.checksumScope())
                ? manifest.checksumScope().trim()
                : "RAW_OBJECT";
        if (!"RAW_OBJECT".equalsIgnoreCase(checksumScope)) {
            return false;
        }
        return manifest.checksumValue().trim().matches("(?i)[0-9a-f]{64}");
    }

    private boolean verifyObjectChecksum(String objectName, long expectedSize, String expectedChecksum, Lease lease)
            throws NoSuchAlgorithmException, IOException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytesRead = 0;
        ImportScanLeaseKeepalive keepalive = new ImportScanLeaseKeepalive(scanRepository, lease);
        byte[] buffer = new byte[64 * 1024];
        try (InputStream data = objectStore.get(s3StorageProperties.getBucket(), objectName)) {
            int read;
            while ((read = data.read(buffer)) != -1) {
                if (read > expectedSize - bytesRead) {
                    return false;
                }
                bytesRead += read;
                digest.update(buffer, 0, read);
                keepalive.renewIfDue();
            }
        }
        if (bytesRead != expectedSize) {
            return false;
        }
        String actualChecksum = HexFormat.of().formatHex(digest.digest());
        return actualChecksum.equalsIgnoreCase(expectedChecksum.trim());
    }

    /** 命中规则:成员文件名 ∈ 某清单 requiredFiles 且租户匹配;返回首个命中清单,无则 null。 */
    static BatchManifest matchBatchManifest(List<BatchManifest> manifests, String tenantId, String fileName) {
        for (BatchManifest m : manifests) {
            boolean manifestFileGroupIsIncomplete =
                    m.requiredFiles() == null || m.requiredFiles().isEmpty() || !EmptyValues.hasText(m.fileGroupCode());
            if (manifestFileGroupIsIncomplete) {
                continue;
            }
            if (EmptyValues.hasText(m.tenantId()) && !m.tenantId().equals(tenantId)) {
                continue;
            }
            if (m.requiredFiles().contains(fileName)) {
                return m;
            }
        }
        return null;
    }

    /** 返回可记录的低基数失败原因，调用方仅在等待状态变化时记录。 */
    ManifestRead readBatchManifest(String objectName) {
        try (InputStream in = objectStore.get(s3StorageProperties.getBucket(), objectName)) {
            byte[] bytes = in.readNBytes((int) maxManifestBytes + 1);
            if (bytes.length > maxManifestBytes) {
                return new ManifestRead(null, "MANIFEST_TOO_LARGE");
            }
            BatchManifest manifest = objectMapper.readValue(bytes, BatchManifest.class);
            if (manifest.hasRetiredJobTarget()) {
                return new ManifestRead(null, "MANIFEST_RETIRED");
            }
            return new ManifestRead(manifest, null);
        } catch (JsonProcessingException ex) {
            return new ManifestRead(null, "MANIFEST_INVALID");
        } catch (Exception ex) {
            return new ManifestRead(null, "MANIFEST_READ_FAILED");
        }
    }

    static String baseName(String objectName) {
        return objectName.contains("/") ? objectName.substring(objectName.lastIndexOf('/') + 1) : objectName;
    }

    static String resolveFileFormatType(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        Map<String, String> formatMap = Map.ofEntries(
                Map.entry(".csv", FileTemplateFormat.DELIMITED.code()),
                Map.entry(".xlsx", FileTemplateFormat.EXCEL.code()),
                Map.entry(".xml", FileTemplateFormat.XML.code()),
                Map.entry(".json", FileTemplateFormat.JSON.code()));
        return formatMap.entrySet().stream()
                .filter(e -> lower.endsWith(e.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(FileTemplateFormat.BINARY.code());
    }

    static String sanitizeTrace(String fileName) {
        return fileName == null ? "object" : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    record ManifestRead(BatchManifest manifest, String reason) {}
}
