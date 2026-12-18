package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;

import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@DisplayName("对象存储自动配置的生产凭据校验:凭据缺失与默认弱凭据拒绝,以及本地开发凭据放行")
class S3AutoConfigurationTest {

    @Test
    @DisplayName("生产环境未配置访问凭据时校验失败并提示凭据缺失")
    void shouldRejectMissingCredentials_whenProductionProfile() {
        S3StorageProperties properties = new S3StorageProperties();
        MockEnvironment environment = environmentWithProfile("prod");

        assertThatThrownBy(() -> S3AutoConfiguration.validateCredentialsInProduction(properties, environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("object-storage credentials are not configured");
    }

    @Test
    @DisplayName("预发布环境使用公开的默认管理凭据时校验失败并提示该凭据为已知默认值")
    void shouldRejectKnownDefaultCredentials_whenPreProductionProfile() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setAccessKey("minioadmin");
        properties.setSecretKey("minioadmin123");
        MockEnvironment environment = environmentWithProfile("staging");

        assertThatThrownBy(() -> S3AutoConfiguration.validateCredentialsInProduction(properties, environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("known MinIO default credentials");
    }

    @Test
    @DisplayName("本地环境使用开发用默认凭据时校验通过")
    void shouldAllowDevelopmentCredentials_whenLocalProfile() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setAccessKey("minioadmin");
        properties.setSecretKey("minioadmin123");
        MockEnvironment environment = environmentWithProfile("local");

        assertThatCode(() -> S3AutoConfiguration.validateCredentialsInProduction(properties, environment))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("默认凭据链模式下生产环境不强制静态密钥")
    void shouldAllowDefaultChainWithoutStaticCredentials_whenProductionProfile() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setCredentialsMode(S3StorageProperties.CredentialsMode.DEFAULT_CHAIN);
        MockEnvironment environment = environmentWithProfile("prod");

        assertThatCode(() -> S3AutoConfiguration.validateCredentialsInProduction(properties, environment))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("未配置对外 endpoint 时预签名回退内部 endpoint")
    void shouldFallBackToInternalEndpoint_whenPublicEndpointMissing() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://minio:9000");

        assertThat(S3AutoConfiguration.resolvePresignEndpoint(properties)).isEqualTo("http://minio:9000");
    }

    @Test
    @DisplayName("配置对外 endpoint 时预签名使用对外地址")
    void shouldUsePublicEndpoint_whenConfigured() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://minio:9000");
        properties.setPublicEndpoint("https://objects.example.com");

        assertThat(S3AutoConfiguration.resolvePresignEndpoint(properties)).isEqualTo("https://objects.example.com");
    }

    @Test
    @DisplayName("按配置构造 S3Client 与 S3Presigner,不发起网络请求")
    void shouldBuildClientAndPresigner() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint("http://localhost:19000");
        properties.setBucket("bucket");
        properties.setAccessKey("test-access-key");
        properties.setSecretKey("test-secret-key");
        MockEnvironment environment = new MockEnvironment();

        S3AutoConfiguration configuration = new S3AutoConfiguration();
        try (S3Client client = configuration.s3Client(properties, environment);
                S3Presigner presigner = configuration.s3Presigner(properties)) {
            assertThat(client).isNotNull();
            assertThat(presigner).isNotNull();
        }
    }

    @Test
    @DisplayName("生产环境自动建桶开启时只记录告警,不抛异常")
    void shouldWarnWhenAutoCreateBucketInProduction() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setAutoCreateBucket(true);
        MockEnvironment environment = environmentWithProfile("prod");

        assertThatCode(() -> S3AutoConfiguration.warnAutoCreateBucketInProduction(properties, environment))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("default-chain 凭据模式返回默认凭据链")
    void shouldUseDefaultCredentialsProviderForDefaultChain() {
        S3StorageProperties properties = new S3StorageProperties();
        properties.setCredentialsMode(S3StorageProperties.CredentialsMode.DEFAULT_CHAIN);

        assertThat(S3AutoConfiguration.credentialsProvider(properties)).isInstanceOf(DefaultCredentialsProvider.class);
    }

    @Test
    @DisplayName("default-chain 配置值按宽松绑定解析为 DEFAULT_CHAIN 枚举")
    void shouldBindDefaultChainCredentialsMode() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("batch.storage.s3.endpoint", "http://localhost:19000")
                .withProperty("batch.storage.s3.bucket", "batch-dev")
                .withProperty("batch.storage.s3.credentials-mode", "default-chain");

        S3StorageProperties properties = Binder.get(environment)
                .bind("batch.storage.s3", Bindable.of(S3StorageProperties.class))
                .get();

        assertThat(properties.getCredentialsMode()).isEqualTo(S3StorageProperties.CredentialsMode.DEFAULT_CHAIN);
    }

    @Test
    @DisplayName("checksum 策略支持宽松绑定并正确映射到 AWS SDK 枚举")
    void shouldBindAndMapChecksumModes() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("batch.storage.s3.endpoint", "http://localhost:19000")
                .withProperty("batch.storage.s3.bucket", "batch-dev")
                .withProperty("batch.storage.s3.request-checksum-calculation", "when-supported")
                .withProperty("batch.storage.s3.response-checksum-validation", "WHEN_SUPPORTED");

        S3StorageProperties properties = Binder.get(environment)
                .bind("batch.storage.s3", Bindable.of(S3StorageProperties.class))
                .get();

        assertThat(properties.getRequestChecksumCalculation())
                .isEqualTo(S3StorageProperties.ChecksumMode.WHEN_SUPPORTED);
        assertThat(properties.getResponseChecksumValidation())
                .isEqualTo(S3StorageProperties.ChecksumMode.WHEN_SUPPORTED);
        assertThat(S3AutoConfiguration.toAwsRequestChecksumCalculation(properties.getRequestChecksumCalculation()))
                .isEqualTo(RequestChecksumCalculation.WHEN_SUPPORTED);
        assertThat(S3AutoConfiguration.toAwsResponseChecksumValidation(properties.getResponseChecksumValidation()))
                .isEqualTo(ResponseChecksumValidation.WHEN_SUPPORTED);
        assertThat(S3AutoConfiguration.toAwsRequestChecksumCalculation(null))
                .isEqualTo(RequestChecksumCalculation.WHEN_REQUIRED);
        assertThat(S3AutoConfiguration.toAwsResponseChecksumValidation(null))
                .isEqualTo(ResponseChecksumValidation.WHEN_REQUIRED);
    }

    @Test
    @DisplayName("类路径缺少 AWS SDK 时扫描 S3StorageProperties 不抛 ClassNotFoundException")
    void shouldScanS3StoragePropertiesWithoutAwsSdkOnClasspath() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("software.amazon.awssdk"))
                .withUserConfiguration(PropertiesScanTestConfig.class)
                .withPropertyValues(
                        "spring.profiles.active=local",
                        "batch.security.internal-secret=test-secret-for-scan-at-least-32-bytes",
                        "batch.storage.s3.endpoint=http://localhost:19000",
                        "batch.storage.s3.bucket=batch-dev")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(S3StorageProperties.class);
                    S3StorageProperties props = context.getBean(S3StorageProperties.class);
                    assertThat(props.getRequestChecksumCalculation())
                            .isEqualTo(S3StorageProperties.ChecksumMode.WHEN_REQUIRED);
                    assertThat(props.getResponseChecksumValidation())
                            .isEqualTo(S3StorageProperties.ChecksumMode.WHEN_REQUIRED);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @ConfigurationPropertiesScan(basePackageClasses = S3StorageProperties.class)
    static class PropertiesScanTestConfig {}

    private static MockEnvironment environmentWithProfile(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return environment;
    }
}
