package io.github.pinpols.batch.console.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import lombok.Data;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;

/**
 * P2-4: Console-api 读写分离配置（{@code batch.console.read-replica}）。
 *
 * <p>启用后：
 *
 * <ul>
 *   <li>{@code @Transactional(readOnly = true)} 标注的查询路由到从库 HikariPool
 *   <li>读写事务（默认 readOnly=false）走主库 HikariPool
 *   <li>{@link RouteToPrimary @RouteToPrimary} 注解强制走主库（read-after-write 场景）
 *   <li>从库连接连续失败 ≥ {@code failureThreshold} 次后 fail-open 降级到主库，进入 {@code quarantineSeconds} 隔离期
 * </ul>
 *
 * <p>启用控制：实际默认由 application.yml 的 {@code ${BATCH_CONSOLE_READ_REPLICA_ENABLED:true}} 决定（生产 + 本地
 * docker-compose + .env.example 都为 true）；测试在 application-test.yml 覆盖为 {@code false}。Java 字段默认
 * {@code false} 仅作 yml 完全缺失时的回退。
 */
@Data
@Validated
@ConfigurationProperties(prefix = "batch.console.read-replica")
public class ReadReplicaProperties {

    /**
     * 读写分离总开关。yml fallback {@code true}；测试 {@code false}。关闭时不创建从库 连接池，行为同 Spring Boot 默认主 DataSource。
     */
    private boolean enabled = false;

    /** fail-open 触发阈值：连续从库连接失败次数。默认 3，达阈值后进入 quarantine。 */
    @Min(1)
    private int failureThreshold = 3;

    /** quarantine 持续秒数：进入隔离期内所有读查询走主库；期满后下次请求重试从库。默认 30s。 */
    @Min(1)
    private int quarantineSeconds = 30;

    /**
     * lag-aware quarantine 阈值(秒)。从库 replay_lag 超过此值视为「连得上但数据严重过期」, 触发 quarantine。0 = 禁用 lag
     * 检查(只看连接失败,默认 30s)。
     *
     * <p>背景:2026-05 本地 dev env 主从断了 11 天,旧的 connection-failure-only circuit breaker 检测不出来(replica
     * 一直能响应,只是 replay 停滞)。
     */
    @Min(0)
    private int lagThresholdSeconds = 30;

    /** lag 检查间隔(秒)。0 = 禁用定期 lag 检查。默认 10s。 */
    @Min(0)
    private int lagCheckIntervalSeconds = 10;

    @Valid
    private Pool primary = new Pool();

    @Valid
    private Pool replica = new Pool();

    /** 主从连接池共用的配置 schema —— DRY 替代原先 Primary/Replica 双份重复定义（docs/agent-baseline.md §分支消除规则）。 */
    @Data
    public static class Pool {
        private String url;
        private String username;
        private String password;
        private String driverClassName = "org.postgresql.Driver";

        @Min(1)
        private int maximumPoolSize = 16;

        @Min(0)
        private int minimumIdle = 2;

        /** 获取连接超时（毫秒）。海量场景压低到 5s 避免 worker 堆积。 */
        @Min(250)
        private long connectionTimeoutMillis = 5_000L;

        /** Hikari validation timeout（毫秒）。 */
        @Min(250)
        private long validationTimeoutMillis = 3_000L;

        /** 连接最大空闲时间（毫秒）。 */
        @Min(0)
        private long idleTimeoutMillis = 600_000L;

        /** 连接最大寿命（毫秒）。需小于 PG/中间网络的 idle timeout。 */
        @Min(0)
        private long maxLifetimeMillis = 1_800_000L;

        /** 连接泄漏检测阈值（毫秒）。0=禁用；建议 60_000 ~ 120_000，能在日志里抓到 Connection 没归还的代码栈。 */
        @Min(0)
        private long leakDetectionThresholdMillis = 0L;
    }
}
