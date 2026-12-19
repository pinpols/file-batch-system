package io.github.pinpols.batch.common.redis;

import io.github.pinpols.batch.common.utils.EmptyValues;

public final class BatchRedisKeys {

    public static final String OUTBOX_CIRCUIT = "circuit:outbox_publish";

    /** Console 配置包 Excel 上传暂存 key 前缀；后接一次性 upload token。 */
    public static final String CONSOLE_TENANT_CONFIG_UPLOAD_PREFIX = "batch:console:tenant-config-upload:";

    /** 配置失效广播 channel；Console 发布，Orchestrator/Console 订阅。 */
    public static final String CONFIG_INVALIDATION_CHANNEL = "batch:config:invalidation";

    /** Console OIDC 授权请求暂存 key 前缀；后接浏览器会话标识。 */
    public static final String CONSOLE_OIDC_AUTH_REQUEST_PREFIX = "batch:console:oidc:auth-request:";

    /** Console 实时事件广播 channel。 */
    public static final String CONSOLE_REALTIME_CHANNEL = "batch:console:realtime";

    /** Console 实时事件回放缓冲 key 前缀。 */
    public static final String CONSOLE_REALTIME_BUFFER_PREFIX = "batch:console:realtime:buffer:";

    /** Console 登录会话 key 前缀。 */
    public static final String CONSOLE_AUTH_SESSION_PREFIX = "batch:console:auth:session:";

    /** Console AI 诊断快照执行事实 Redis 键前缀（多节点共享）。 */
    public static final String CONSOLE_AI_DIAGNOSIS_SNAPSHOT_PREFIX = "batch:console:ai:diagnosis:snapshot:";

    /** Orchestrator Redis 成员集合 key；共享 Redis 的不同部署必须使用不同值。 */
    public static final String ORCHESTRATOR_MEMBERS = "batch:orchestrator:members";

    private BatchRedisKeys() {}

    public static String consoleTenantConfigUploadPrefix() {
        return CONSOLE_TENANT_CONFIG_UPLOAD_PREFIX;
    }

    public static String configInvalidationChannel() {
        return CONFIG_INVALIDATION_CHANNEL;
    }

    public static String consoleOidcAuthRequestPrefix() {
        return CONSOLE_OIDC_AUTH_REQUEST_PREFIX;
    }

    public static String consoleRealtimeChannel() {
        return CONSOLE_REALTIME_CHANNEL;
    }

    public static String consoleRealtimeBufferPrefix() {
        return CONSOLE_REALTIME_BUFFER_PREFIX;
    }

    public static String consoleAuthSessionPrefix() {
        return CONSOLE_AUTH_SESSION_PREFIX;
    }

    public static String orchestratorMembers() {
        return ORCHESTRATOR_MEMBERS;
    }

    /**
     * 租户动作限流令牌桶 key：每 (tenantId, action) 一个 Bucket4j 桶。不含时间窗——令牌桶状态由 bucket4j 在 Redis 侧按 refill
     * 速率累积，无需客户端窗口对齐。
     */
    public static String rateLimitBucket(String tenantId, String action) {
        String safeTenantId = safe(tenantId);
        String safeAction = safe(action);
        return "ratelimit:%s:%s".formatted(safeTenantId, safeAction);
    }

    public static String outboxCircuit() {
        return OUTBOX_CIRCUIT;
    }

    public static String shedLock(String environment, String name) {
        String safeEnvironment = safe(environment);
        String safeName = safe(name);
        return "shedlock:%s:%s".formatted(safeEnvironment, safeName);
    }

    public static String config(String tenantId, String type, String code) {
        String safeTenantId = safe(tenantId);
        String safeType = safe(type);
        String safeCode = safe(code);
        return "config:%s:%s:%s".formatted(safeTenantId, safeType, safeCode);
    }

    public static String configInvalidationGlobalRevision() {
        return "config:invalidation:revision:global";
    }

    public static String configInvalidationKeyRevision(String tenantId, String type, String code) {
        String safeTenantId = safe(tenantId);
        String safeType = safe(type);
        String safeCode = safe(code);
        return "config:invalidation:revision:%s:%s:%s".formatted(safeTenantId, safeType, safeCode);
    }

    public static String fileGovernanceMetrics(String tenantId) {
        return "metrics:file_governance:%s".formatted(safe(tenantId));
    }

    /**
     * 配额运行时状态 Hash key：每 (tenantId, scope, ownerCode) 一份；scope 取值 TENANT_JOBS / TENANT_PARTITIONS /
     * QUEUE_JOBS / QUEUE_PARTITIONS。
     */
    public static String quotaState(String tenantId, String scope, String ownerCode) {
        String safeTenantId = safe(tenantId);
        String safeScope = safe(scope);
        String safeOwnerCode = safe(ownerCode);
        return "quota:state:%s:%s:%s".formatted(safeTenantId, safeScope, safeOwnerCode);
    }

    /** 配额状态索引（按租户）：用于 snapshot 调度器扫描某租户下所有 owner，避免全库 SCAN。 */
    public static String quotaStateIndex(String tenantId) {
        return "quota:index:%s".formatted(safe(tenantId));
    }

    /** Pipeline 实时阶段进度样本 Hash key：按 (tenantId, pipelineInstanceId) 跨副本共享，由 TTL 控制过期。 */
    public static String pipelineStageProgress(String tenantId, Long pipelineInstanceId) {
        String safeTenantId = safe(tenantId);
        String safePipelineId = pipelineInstanceId == null ? "_" : String.valueOf(pipelineInstanceId);
        return "progress:pipeline:%s:%s".formatted(safeTenantId, safePipelineId);
    }

    private static String safe(String value) {
        if (EmptyValues.isBlank(value)) {
            return "_";
        }
        return value.replace(':', '_');
    }
}
