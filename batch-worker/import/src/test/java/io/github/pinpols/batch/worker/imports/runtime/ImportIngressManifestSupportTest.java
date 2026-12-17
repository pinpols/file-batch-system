package io.github.pinpols.batch.worker.imports.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.worker.imports.config.ImportScannerProperties;

@DisplayName("导入扫描清单协作者: sidecar 校验和验证、batch 清单读取、格式推导与命名规则")
class ImportIngressManifestSupportTest {

    @Test
    @DisplayName("覆盖 sidecar 校验成功/失败、batch 清单解析与文件名工具方法")
    void shouldVerifySidecarAndBatchManifests() throws Exception {
        ImportScannerProperties scannerProps = new ImportScannerProperties();
        scannerProps.setDoneFileSuffix(".chk");
        scannerProps.setDoneFileNaming("REPLACE_EXTENSION");
        S3StorageProperties s3Props = new S3StorageProperties();
        s3Props.setBucket("bkt");
        BatchObjectStore store = mock(BatchObjectStore.class);
        ImportIngressScanRepository repo = mock(ImportIngressScanRepository.class);
        ObjectMapper mapper = new ObjectMapper();

        ImportIngressManifestSupport support =
                new ImportIngressManifestSupport(scannerProps, s3Props, store, mapper, repo, 4096);

        assertThat(support.resolveDoneMarker("dir/data.csv")).isEqualTo("dir/data.chk");
        assertThat(support.resolveDoneMarker("dir/noext")).isEqualTo("dir/noext.chk");
        assertThat(ImportIngressManifestSupport.resolveFileFormatType("a.xlsx")).isEqualTo("EXCEL");
        assertThat(ImportIngressManifestSupport.resolveFileFormatType("a.bin")).isEqualTo("BINARY");
        assertThat(ImportIngressManifestSupport.sanitizeTrace(null)).isEqualTo("object");

        byte[] data = "hello-world".getBytes(StandardCharsets.UTF_8);
        String sha =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        String validJson = """
                {"schemaVersion":"file-sidecar-manifest-v1","fileName":"data.csv","sizeBytes":11,"checksumType":"SHA-256","checksumValue":"%s","checksumScope":"RAW_OBJECT"}
                """.formatted(sha);
        when(store.get("bkt", "dir/data.chk"))
                .thenReturn(new ByteArrayInputStream(validJson.getBytes(StandardCharsets.UTF_8)));
        when(store.get("bkt", "dir/data.csv")).thenReturn(new ByteArrayInputStream(data));
        assertThat(support.readAndVerifyManifest("dir/data.chk", "dir/data.csv", data.length, null))
                .isNotNull();

        // Size mismatch
        when(store.get("bkt", "dir/data.chk"))
                .thenReturn(new ByteArrayInputStream(validJson.getBytes(StandardCharsets.UTF_8)));
        assertThat(support.readAndVerifyManifest("dir/data.chk", "dir/data.csv", 99L, null))
                .isNull();

        // Batch manifest invalid JSON & valid JSON
        when(store.get("bkt", "m-bad.json"))
                .thenReturn(new ByteArrayInputStream("{bad".getBytes(StandardCharsets.UTF_8)));
        assertThat(support.readBatchManifest("m-bad.json").reason()).isEqualTo("MANIFEST_INVALID");

        String batchJson = """
                {"schemaVersion":"batch-manifest-v1","tenantId":"t1","fileGroupCode":"grp","requiredFiles":["data.csv"]}
                """;
        when(store.get("bkt", "m-ok.json"))
                .thenReturn(new ByteArrayInputStream(batchJson.getBytes(StandardCharsets.UTF_8)));
        var read = support.readBatchManifest("m-ok.json");
        assertThat(read.reason()).isNull();
        assertThat(ImportIngressManifestSupport.matchBatchManifest(List.of(read.manifest()), "t1", "data.csv"))
                .isNotNull();
        assertThat(ImportIngressManifestSupport.matchBatchManifest(List.of(read.manifest()), "t2", "data.csv"))
                .isNull();
    }
}
