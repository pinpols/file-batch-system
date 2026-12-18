package io.github.pinpols.batch.common.config;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.health.S3HealthIndicator;
import io.github.pinpols.batch.common.utils.EmptyValues;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.api.RetryStrategy;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Slf4j
@AutoConfiguration
@ConditionalOnClass(S3Client.class)
// 与 BatchObjectStoreAutoConfiguration 的 S3 分支同条件:backend=filesystem 时不实例化 S3Client/
// S3Presigner/健康探针——否则会对不存在的 endpoint 发 headBucket,把 readiness 拉 DOWN。
@ConditionalOnProperty(name = "batch.storage.backend", havingValue = "s3", matchIfMissing = true)
@EnableConfigurationProperties(S3StorageProperties.class)
/** 根据存储配置装配 S3 客户端与对象存储实现。 */
public class S3AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public S3Client s3Client(S3StorageProperties p, Environment environment) {
        validateCredentialsInProduction(p, environment);
        warnAutoCreateBucketInProduction(p, environment);
        Apache5HttpClient.Builder http = Apache5HttpClient.builder()
                .connectionTimeout(Duration.ofMillis(p.getConnectTimeoutMs()))
                .socketTimeout(Duration.ofMillis(p.getReadTimeoutMs()));
        S3ClientBuilder b = S3Client.builder();
        URI endpoint = URI.create(p.getEndpoint());
        b.endpointOverride(endpoint)
                .credentialsProvider(credentialsProvider(p))
                .forcePathStyle(p.isPathStyleEnabled())
                // 默认关掉 AWS SDK v2 >=2.30 的 WHEN_SUPPORTED 请求校验和(CRC32 + aws-chunked trailer):
                // 多数 S3 兼容后端不识别该 trailer,会回 501/签名错误；确需 AWS 原生行为时通过配置打开。
                .requestChecksumCalculation(toAwsRequestChecksumCalculation(p.getRequestChecksumCalculation()))
                .responseChecksumValidation(toAwsResponseChecksumValidation(p.getResponseChecksumValidation()))
                .httpClientBuilder(http)
                .region(EmptyValues.hasText(p.getRegion()) ? Region.of(p.getRegion()) : Region.US_EAST_1);
        RetryStrategy retryStrategy = buildRetryStrategy(p);
        if (retryStrategy != null) {
            b.overrideConfiguration(ClientOverrideConfiguration.builder()
                    .retryStrategy(retryStrategy)
                    .build());
        }
        return b.build();
    }

    /**
     * 按配置构造重试策略;{@code maxAttempts<=0 且非 adaptive} 时返回 null(走 SDK 默认,不覆盖)。adaptive=自适应限流退避,
     * 否则标准指数退避;{@code maxAttempts>0} 时覆盖最大尝试次数。
     */
    private static RetryStrategy buildRetryStrategy(S3StorageProperties p) {
        if (p.getMaxAttempts() <= 0 && !p.isAdaptiveRetry()) {
            return null;
        }
        RetryStrategy base = p.isAdaptiveRetry()
                ? AwsRetryStrategy.adaptiveRetryStrategy()
                : AwsRetryStrategy.standardRetryStrategy();
        if (p.getMaxAttempts() > 0) {
            return base.toBuilder().maxAttempts(p.getMaxAttempts()).build();
        }
        return base;
    }

    @Bean
    @ConditionalOnMissingBean
    public S3Presigner s3Presigner(S3StorageProperties p) {
        URI endpoint = URI.create(resolvePresignEndpoint(p));
        S3Presigner.Builder presignerBuilder =
                S3Presigner.builder().endpointOverride(endpoint).credentialsProvider(credentialsProvider(p));
        S3Configuration serviceConfiguration = S3Configuration.builder()
                .pathStyleAccessEnabled(p.isPathStyleEnabled())
                .build();
        return presignerBuilder
                .serviceConfiguration(serviceConfiguration)
                .region(EmptyValues.hasText(p.getRegion()) ? Region.of(p.getRegion()) : Region.US_EAST_1)
                .build();
    }

    static RequestChecksumCalculation toAwsRequestChecksumCalculation(S3StorageProperties.ChecksumMode mode) {
        return mode == S3StorageProperties.ChecksumMode.WHEN_SUPPORTED
                ? RequestChecksumCalculation.WHEN_SUPPORTED
                : RequestChecksumCalculation.WHEN_REQUIRED;
    }

    static ResponseChecksumValidation toAwsResponseChecksumValidation(S3StorageProperties.ChecksumMode mode) {
        return mode == S3StorageProperties.ChecksumMode.WHEN_SUPPORTED
                ? ResponseChecksumValidation.WHEN_SUPPORTED
                : ResponseChecksumValidation.WHEN_REQUIRED;
    }

    static AwsCredentialsProvider credentialsProvider(S3StorageProperties properties) {
        if (properties.getCredentialsMode() == S3StorageProperties.CredentialsMode.DEFAULT_CHAIN) {
            return DefaultCredentialsProvider.builder().build();
        }
        AwsBasicCredentials basicCredentials =
                AwsBasicCredentials.create(properties.getAccessKey(), properties.getSecretKey());
        return StaticCredentialsProvider.create(basicCredentials);
    }

    static String resolvePresignEndpoint(S3StorageProperties properties) {
        return EmptyValues.hasText(properties.getPublicEndpoint())
                ? properties.getPublicEndpoint()
                : properties.getEndpoint();
    }

    static void warnAutoCreateBucketInProduction(S3StorageProperties properties, Environment environment) {
        if (!properties.isAutoCreateBucket() || !BatchProfileSupport.isProductionProfile(environment)) {
            return;
        }
        log.warn("batch.storage.s3.auto-create-bucket=true in production profile; managed object storage usually"
                + " pre-creates buckets and the runtime credential has no CreateBucket permission. Set"
                + " BATCH_S3_AUTO_CREATE_BUCKET=false when the bucket is managed externally.");
    }

    static void validateCredentialsInProduction(S3StorageProperties properties, Environment environment) {
        if (properties.getCredentialsMode() != S3StorageProperties.CredentialsMode.STATIC) {
            return;
        }
        if (!BatchProfileSupport.isProductionProfile(environment)) {
            return;
        }
        String accessKey = properties.getAccessKey() == null
                ? ""
                : properties.getAccessKey().trim();
        String secretKey = properties.getSecretKey() == null
                ? ""
                : properties.getSecretKey().trim();
        if (accessKey.isEmpty() || secretKey.isEmpty()) {
            throw new IllegalStateException(
                    "FATAL: production object-storage credentials are not configured; inject them through BATCH_S3_ACCESS_KEY / BATCH_S3_SECRET_KEY");
        }
        boolean usesDefaultStorageCredentials =
                "minioadmin".equals(accessKey) || "minioadmin".equals(secretKey) || "minioadmin123".equals(secretKey);
        if (usesDefaultStorageCredentials) {
            throw new IllegalStateException(
                    "FATAL: production object storage still uses known MinIO default credentials; inject real credentials");
        }
    }

    @Bean("s3HealthIndicator")
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnProperty(
            prefix = "management.health.s3",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnMissingBean(name = "s3HealthIndicator")
    public HealthIndicator s3HealthIndicator(S3Client s3Client, S3StorageProperties p) {
        return new S3HealthIndicator(s3Client, p);
    }
}
