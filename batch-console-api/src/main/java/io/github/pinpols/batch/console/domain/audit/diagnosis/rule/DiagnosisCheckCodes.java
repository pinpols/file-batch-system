package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

/** 服务端授权呈现的只读检查项代码。 */
public final class DiagnosisCheckCodes {

    public static final String REFRESH_STALE_OR_CONFLICTED_SNAPSHOT = "REFRESH_STALE_OR_CONFLICTED_SNAPSHOT";
    public static final String INSPECT_LATEST_ATTEMPT = "INSPECT_LATEST_ATTEMPT";
    public static final String VERIFY_CURRENT_INSTANCE_STATUS = "VERIFY_CURRENT_INSTANCE_STATUS";
    public static final String COLLECT_MISSING_DIAGNOSIS_FACTS = "COLLECT_MISSING_DIAGNOSIS_FACTS";

    public static final String INSPECT_EXECUTION_LOGS = "INSPECT_EXECUTION_LOGS";
    public static final String CHECK_DOWNSTREAM_INFRA_HEALTH = "CHECK_DOWNSTREAM_INFRA_HEALTH";
    public static final String INSPECT_DATA_QUALITY_VIOLATIONS = "INSPECT_DATA_QUALITY_VIOLATIONS";
    public static final String INSPECT_BUSINESS_RULE_REJECTION = "INSPECT_BUSINESS_RULE_REJECTION";
    public static final String VERIFY_JOB_AND_CHANNEL_CONFIG = "VERIFY_JOB_AND_CHANNEL_CONFIG";
    public static final String CHECK_UPSTREAM_DEPENDENCIES = "CHECK_UPSTREAM_DEPENDENCIES";
    public static final String CHECK_TIMEOUT_AND_WORKER_HEALTH = "CHECK_TIMEOUT_AND_WORKER_HEALTH";
    public static final String INSPECT_FAILED_STEP_CONTEXT = "INSPECT_FAILED_STEP_CONTEXT";
    public static final String INSPECT_FAILED_TASKS = "INSPECT_FAILED_TASKS";
    public static final String COMPARE_ATTEMPT_HISTORY = "COMPARE_ATTEMPT_HISTORY";

    public static final String CHECK_TERMINAL_ACTIVE_CHILDREN = "CHECK_TERMINAL_ACTIVE_CHILDREN";
    public static final String CHECK_WORKER_GROUP_CAPACITY = "CHECK_WORKER_GROUP_CAPACITY";
    public static final String CHECK_SHARED_POOL_ROUTING = "CHECK_SHARED_POOL_ROUTING";
    public static final String CHECK_ELIGIBLE_ROUTES = "CHECK_ELIGIBLE_ROUTES";
    public static final String VERIFY_WORKER_REGISTRY_STATUS = "VERIFY_WORKER_REGISTRY_STATUS";
    public static final String CHECK_EXPIRED_TASK_LEASES = "CHECK_EXPIRED_TASK_LEASES";
    public static final String CHECK_OUTBOX_DELIVERY_STATUS = "CHECK_OUTBOX_DELIVERY_STATUS";
    public static final String CHECK_OUTBOX_BACKLOG = "CHECK_OUTBOX_BACKLOG";
    public static final String CHECK_READY_TASK_DISPATCH = "CHECK_READY_TASK_DISPATCH";
    public static final String CHECK_RUNNING_TASK_PROGRESS = "CHECK_RUNNING_TASK_PROGRESS";

    private DiagnosisCheckCodes() {}
}
