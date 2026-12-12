package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

/**
 * 诊断事实的可用性状态。
 *
 * <p>严格区分“已知零值（{@link #KNOWN}）”与“未采集/无权限/超时/过期/冲突”，禁止缺测填零或由缺失反推对象存在。
 */
public enum FactAvailability {
    /** 已采集且有效，{@code value} 表达真实值（允许为 0）。 */
    KNOWN,
    /** 当前场景或数据源未采集该项事实。 */
    NOT_COLLECTED,
    /** 当前主体无权限读取该字段；外发投影时必须省略。 */
    UNAUTHORIZED,
    /** 采集超时，禁止当作 0 或触发依赖该事实的规则发现。 */
    TIMED_OUT,
    /** 事实超出有效期，需重新采集。 */
    STALE,
    /** 跨查询出现重试切换或终态冲突。 */
    CONFLICT
}
