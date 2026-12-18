package io.github.pinpols.batch.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import lombok.Data;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 对象存储（S3 协议）连接配置。绑定前缀 {@code batch.storage.s3}。
 *
 * <p>底层用 AWS SDK for Java v2（S3 协议通用客户端），故同一套配置可接 自建 MinIO / Ceph、AWS S3、阿里云 OSS（S3 兼容）、腾讯云 COS（S3
 * 兼容）等——换后端只改本配置，不换 SDK、不改业务代码。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "batch.storage.s3")
public class S3StorageProperties {

    @NotBlank(message = "batch.storage.s3.endpoint must not be blank")
    private String endpoint;

    /**
     * 预签名 URL 使用的对外 endpoint。留空时回退 {@link #endpoint}。容器内 endpoint 常为 {@code http://minio:9000}，
     * 宿主浏览器不可达；托管对象存储需要独立公网/对外域名时在这里配置。
     */
    private String publicEndpoint;

    private String accessKey;
    private String secretKey;

    /** 凭据模式：{@code static}（默认，显式 AK/SK）或 {@code default-chain}（环境变量 / IRSA / STS / 实例角色）。 */
    private CredentialsMode credentialsMode = CredentialsMode.STATIC;

    /**
     * 启动自检是否对预签名 URL 发一次服务端 GET。默认 {@code false}；开启只证明服务端网络可达， 浏览器可达性仍需目标环境人工验证。
     */
    private boolean verifyPresignReachable = false;

    @NotBlank(message = "batch.storage.s3.bucket must not be blank")
    private String bucket;

    /**
     * S3 区域。AWS / 阿里 OSS / 腾讯 COS 走 SigV4 签名时必填（如 {@code us-east-1} / {@code oss-cn-hangzhou} /
     * {@code ap-guangzhou}）；自建 S3 兼容服务可留空，运行时会回退 {@code us-east-1} 以满足 AWS SDK 构造要求。
     */
    private String region;

    /**
     * 是否在 bucket 不存在时自动创建。自建对象存储默认 {@code true}（开发期便利）。 托管云（S3/OSS/COS）bucket 通常已预建、凭据无
     * CreateBucket 权限，应设 {@code false}，否则启动期建桶会撞 AccessDenied。
     */
    private boolean autoCreateBucket = true;

    /**
     * 是否启用 path-style 访问。自建 S3 兼容服务通常需要 {@code true}；AWS S3 标准域名、部分云厂商可设 {@code false} 使用 virtual-hosted
     * style。
     */
    private boolean pathStyleEnabled = true;

    /** 请求 checksum 计算策略。默认 WHEN_REQUIRED，避免部分 S3 兼容后端不支持 aws-chunked trailer。 */
    private ChecksumMode requestChecksumCalculation = ChecksumMode.WHEN_REQUIRED;

    /** 响应 checksum 校验策略。默认 WHEN_REQUIRED，和请求侧保持兼容优先。 */
    private ChecksumMode responseChecksumValidation = ChecksumMode.WHEN_REQUIRED;

    /** 建立 TCP 连接超时（ms）。后端挂/不可达时快速失败，不拖慢 worker 线程。 */
    @Min(value = 1, message = "batch.storage.s3.connect-timeout-ms must be at least 1")
    private long connectTimeoutMs = 5000L;

    /**
     * socket 空闲超时（ms）。Apache HTTP client 的 {@code socketTimeout} 对读写统一生效——大文件 put/get 时 socket
     * 空闲超过此值即断,无独立的 write timeout 可配。
     */
    @Min(value = 1, message = "batch.storage.s3.read-timeout-ms must be at least 1")
    private long readTimeoutMs = 30000L;

    /** 大对象上传是否启用 multipart。 */
    private boolean multipartEnabled = true;

    /** 文件大小达到该阈值后使用 multipart。默认 64MiB。 */
    @Min(value = 1, message = "batch.storage.s3.multipart-threshold-bytes must be at least 1")
    private long multipartThresholdBytes = 64L * 1024 * 1024;

    /** multipart 单 part 大小。S3 要求非最后 part 至少 5MiB，默认 16MiB。 */
    @Min(value = 1, message = "batch.storage.s3.multipart-part-size-bytes must be at least 1")
    private int multipartPartSizeBytes = 16 * 1024 * 1024;

    /** 客户端最大尝试次数(含首次)。{@code <=0} 表示不覆盖、走 AWS SDK 默认(standard 模式 3 次)。批量洪峰下可调高扛瞬时 503/限流。 */
    private int maxAttempts = 0;

    /**
     * 是否用自适应重试模式(client-side rate limiting,遇限流主动退避)。批处理高并发打对象存储时建议开;默认 false(走标准 指数退避)。仅在 {@link
     * #maxAttempts} {@code >0} 或本项为 true 时才覆盖 SDK 默认重试策略。
     */
    private boolean adaptiveRetry = false;

    public enum CredentialsMode {
        STATIC,
        DEFAULT_CHAIN
    }

    /**
     * S3 请求/响应 checksum 策略（纯 JDK 枚举，避免无 AWS SDK 依赖的服务扫描 {@code @ConfigurationProperties} 时触发
     * {@code ClassNotFoundException}）。
     */
    public enum ChecksumMode {
        WHEN_SUPPORTED,
        WHEN_REQUIRED
    }
}
