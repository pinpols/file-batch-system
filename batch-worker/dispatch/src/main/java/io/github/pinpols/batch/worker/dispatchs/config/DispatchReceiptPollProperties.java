package io.github.pinpols.batch.worker.dispatchs.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/** 分发回执轮询配置属性。 */
@Data
@ConfigurationProperties(prefix = "batch.worker.dispatch.receipt-poll")
public class DispatchReceiptPollProperties {

    private boolean enabled = true;
    private long intervalMillis = 60_000L;
    private int batchSize = 50;

    /** 回执 HTTP 连接超时，单位毫秒。 */
    private long connectTimeoutMillis = 5_000L;

    /** 回执 HTTP 读取超时，单位毫秒。 */
    private long readTimeoutMillis = 15_000L;

    /** 回执 HTTP 写入超时，单位毫秒。 */
    private long writeTimeoutMillis = 5_000L;

    /** 回执 HTTP 单次调用总超时，单位毫秒。 */
    private long callTimeoutMillis = 30_000L;

    /**
     * 仅轮询 dispatched_at &gt; now() - 此值 的记录,防止历史 zombie PENDING 行(如旧 E2E 测试遗留)永远刷 WARN。 默认 7
     * 天,生产可调更短(如 24h);超时未确认的 PENDING 应由独立的 zombie-archive 任务处理。
     */
    private long pendingMaxAgeSeconds = 7L * 24 * 60 * 60;

    /**
     * 领取租约（秒）：领取后此时间内其他副本不得重复领取；进程退出后到期自动可再领。 应覆盖一批行的最长处理时间（行数 ×
     * HTTP 总超时）。
     */
    private long claimLeaseSeconds = 180L;

    /** 每次领取的行数；有效值还会被「单轮预算 ÷ 单次调用超时」进一步限制，避免一批行超出预算或租约。 */
    private int claimChunkSize = 4;

    /** 未确认/暂时失败/缺少轮询配置后的首次退避秒数，按 2 的幂递增。 */
    private long backoffBaseSeconds = 60L;

    /** 退避上限秒数。 */
    private long backoffMaxSeconds = 1_800L;

    /** 单轮处理时间预算（毫秒）；超过后不再领取新行，把剩余工作留给下一轮。 */
    private long roundBudgetMillis = 120_000L;
}
