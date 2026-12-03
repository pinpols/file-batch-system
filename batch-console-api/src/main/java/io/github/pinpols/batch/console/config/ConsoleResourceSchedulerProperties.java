package io.github.pinpols.batch.console.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/** Console 读取的资源调度配置；与 orchestrator 共用 {@code batch.resource-scheduler} 前缀。 */
@Data
@ConfigurationProperties(prefix = "batch.resource-scheduler")
public class ConsoleResourceSchedulerProperties {

    /**
     * 平台共享 Worker 池的归属租户。为空表示不回退；非空时仅允许开启
     * {@code allow_shared_worker_fallback} 的租户在无专属 ONLINE Worker 时回退该池。
     */
    private String sharedTenantFallback = "";
}
