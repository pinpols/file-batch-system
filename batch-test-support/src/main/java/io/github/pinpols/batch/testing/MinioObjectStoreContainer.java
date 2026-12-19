package io.github.pinpols.batch.testing;

import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import lombok.Getter;

/** 集成测试使用的 MinIO 测试容器封装；通用入口请使用 {@link TestObjectStoreEndpoint}。 */
public final class MinioObjectStoreContainer extends GenericContainer<MinioObjectStoreContainer>
        implements TestObjectStoreEndpoint {

    private static final int MINIO_API_PORT = 9000;
    private static final int MINIO_CONSOLE_PORT = 9001;
    private static final DockerImageName IMAGE = DockerImageName.parse(TestContainerImages.MINIO);

    @Getter
    private final String accessKey;

    @Getter
    private final String secretKey;

    @Getter
    private final String defaultBucket;

    public MinioObjectStoreContainer() {
        this("minioadmin", "minioadmin123", "batch-test");
    }

    public MinioObjectStoreContainer(String accessKey, String secretKey, String defaultBucket) {
        super(IMAGE);
        this.accessKey = accessKey;
        this.secretKey = secretKey;
        this.defaultBucket = defaultBucket;
        withEnv("LANG", TestContainerImages.UTF8_LOCALE);
        withEnv("LC_ALL", TestContainerImages.UTF8_LOCALE);
        TestContainerLabels.markOwned(this);
        withExposedPorts(MINIO_API_PORT, MINIO_CONSOLE_PORT);
        withEnv("MINIO_ROOT_USER", accessKey);
        withEnv("MINIO_ROOT_PASSWORD", secretKey);
        withCommand("server", "/bitnami/minio/data", "--console-address", ":9001");
        // 等待 S3 API 端口 HTTP /minio/health/ready 返回 200，避免仅凭 TCP 端口监听放行时
        // Bitnami MinIO 尚未完成就绪初始化导致后续 S3 PUT/DELETE 偶发 405/503（V7-TEST-5）。
        waitingFor(Wait.forHttp("/minio/health/ready")
                .forPort(MINIO_API_PORT)
                .forStatusCode(200)
                .withStartupTimeout(Duration.ofMinutes(2)));
    }

    @Override
    public void start() {
        super.start();
        ensureBucketExists(defaultBucket);
    }

    public String getEndpoint() {
        return "http://" + getHost() + ":" + getMappedPort(MINIO_API_PORT);
    }

    @Override
    public final boolean equals(Object other) {
        return super.equals(other);
    }

    @Override
    public final int hashCode() {
        return super.hashCode();
    }
}
