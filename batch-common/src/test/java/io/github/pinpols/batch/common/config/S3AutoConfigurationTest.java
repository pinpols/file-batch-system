package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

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

    private static MockEnvironment environmentWithProfile(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return environment;
    }
}
