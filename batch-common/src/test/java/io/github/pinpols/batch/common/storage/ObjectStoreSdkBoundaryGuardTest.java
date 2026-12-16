package io.github.pinpols.batch.common.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 对象存储 SDK 边界守护（B0 / B1）：AWS SDK ({@code software.amazon.awssdk.*}) 只允许出现在
 * {@code batch-common} 已登记的对象存储适配器、装配与健康检查文件中；业务模块必须经 {@link BatchObjectStore} 端口访问。
 */
@DisplayName("对象存储边界守护: 主源码使用 AWS SDK 必须命中 batch-common 允许清单")
class ObjectStoreSdkBoundaryGuardTest {

    private static final String AWS_SDK_PREFIX = "software.amazon.awssdk.";

    private static final Set<String> ALLOWED_MAIN_JAVA_FILES = Set.of(
            "batch-common/src/main/java/io/github/pinpols/batch/common/config/BatchObjectStoreAutoConfiguration.java",
            "batch-common/src/main/java/io/github/pinpols/batch/common/config/S3AutoConfiguration.java",
            "batch-common/src/main/java/io/github/pinpols/batch/common/config/S3StorageProperties.java",
            "batch-common/src/main/java/io/github/pinpols/batch/common/health/S3HealthIndicator.java",
            "batch-common/src/main/java/io/github/pinpols/batch/common/storage/S3ObjectStore.java",
            "batch-common/src/main/java/io/github/pinpols/batch/common/utils/S3BucketSupport.java");

    @Test
    @DisplayName("扫描主源码时, 引入 AWS SDK 的文件必须全部命中允许清单")
    void shouldKeepAwsSdkUsageOnAllowList_whenScanningMainSources() throws IOException {
        Path repoRoot = locateRepositoryRoot();
        List<String> violations = scanDirectory(repoRoot, ALLOWED_MAIN_JAVA_FILES);
        assertThat(violations)
                .as("""
                        AWS SDK (software.amazon.awssdk.*) 只能出现在 batch-common 已登记的适配器/装配/健康检查中。
                        业务模块与运维探针请统一通过 BatchObjectStore 端口访问对象存储。
                        越界文件:
                        %s
                        """, String.join("\n", new TreeSet<>(violations)))
                .isEmpty();
    }

    @Test
    @DisplayName("反例验证: 非白名单文件引入 AWS SDK 必须被守卫识别并拦截")
    void shouldDetectViolation_whenUnlistedFileImportsAwsSdk() {
        List<String> violations = new ArrayList<>();
        checkFileContent(
                "batch-console-api/src/main/java/io/github/pinpols/batch/console/FakeDirectS3Service.java",
                "import software.amazon.awssdk.services.s3.S3Client;",
                ALLOWED_MAIN_JAVA_FILES,
                violations);
        assertThat(violations)
                .containsExactly(
                        "batch-console-api/src/main/java/io/github/pinpols/batch/console/FakeDirectS3Service.java");
    }

    private static List<String> scanDirectory(Path repoRoot, Set<String> allowList) throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(repoRoot)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> {
                        String relative = repoRoot.relativize(path).toString().replace('\\', '/');
                        // 排除 .git/ 缓存工作树与仅用于集成测试基础设施的 batch-test-support 模块。
                        return !relative.startsWith(".git/") && !relative.startsWith("batch-test-support/");
                    })
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(ObjectStoreSdkBoundaryGuardTest::isMainJava)
                    .forEach(path -> {
                        String relative = repoRoot.relativize(path).toString().replace('\\', '/');
                        checkFileContent(relative, readFile(path), allowList, violations);
                    });
        }
        return violations;
    }

    private static void checkFileContent(
            String relativePath, String content, Set<String> allowList, List<String> violations) {
        if (content.contains(AWS_SDK_PREFIX) && !allowList.contains(relativePath)) {
            violations.add(relativePath);
        }
    }

    private static boolean isMainJava(Path path) {
        String normalized = path.toString().replace('\\', '/');
        return normalized.contains("/src/main/java/") && !normalized.contains("/target/");
    }

    private static Path locateRepositoryRoot() {
        Path candidate = Path.of(System.getProperty("maven.multiModuleProjectDirectory", "."))
                .toAbsolutePath()
                .normalize();
        while (candidate != null) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))
                    && Files.isDirectory(candidate.resolve("batch-common"))
                    && Files.isDirectory(candidate.resolve("batch-console-api"))) {
                return candidate;
            }
            candidate = candidate.getParent();
        }
        throw new IllegalStateException("unable to locate repository root");
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to read " + path, ex);
        }
    }
}
