package io.github.pinpols.batch.console.application.audit.diagnosis;

/**
 * 诊断授权字段范围常量。
 *
 * <p>严格区分普通作业实例只读字段与管理员专属的集群/Worker/Outbox 深度诊断字段，防止仅凭 AI 白名单越权读取 {@code ADMIN_ONLY} 诊断数据。
 */
public final class DiagnosisFieldScopes {

    /** 作业实例基础只读事实（实例状态、失败分类、步骤错误码、是否存在新尝试）。 */
    public static final String BASIC_INSTANCE = "BASIC_INSTANCE";

    /** 集群/Worker/Outbox/租约深度诊断事实（对齐 {@code ConsoleClusterDiagnosticController} 的 {@code ROLE_ADMIN} 边界）。 */
    public static final String CLUSTER_DEEP = "CLUSTER_DEEP";

    private DiagnosisFieldScopes() {}
}
