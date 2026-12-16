package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

/**
 * 诊断事实统一字典码（首批覆盖 {@code JOB_FAILED} 与 {@code JOB_STUCK}）。
 *
 * <p>仅承载受控字典码与标量值语义，不承载自由文本日志或业务明细行。
 */
public final class DiagnosisFactCodes {

    public static final String INSTANCE_STATUS = "INSTANCE_STATUS";
    public static final String CURRENT_ATTEMPT_NO = "CURRENT_ATTEMPT_NO";
    public static final String FAILURE_CLASS = "FAILURE_CLASS";
    public static final String ERROR_CODE = "ERROR_CODE";
    public static final String FAILED_STEP_CODE = "FAILED_STEP_CODE";
    public static final String HAS_NEWER_ATTEMPT = "HAS_NEWER_ATTEMPT";
    public static final String READY_TASK_COUNT = "READY_TASK_COUNT";
    public static final String RUNNING_TASK_COUNT = "RUNNING_TASK_COUNT";
    public static final String FAILED_TASK_COUNT = "FAILED_TASK_COUNT";
    public static final String EXPIRED_LEASE_COUNT = "EXPIRED_LEASE_COUNT";
    public static final String OUTBOX_PENDING_COUNT = "OUTBOX_PENDING_COUNT";
    public static final String OUTBOX_FAILED_COUNT = "OUTBOX_FAILED_COUNT";
    public static final String TARGET_GROUP_ONLINE_WORKERS = "TARGET_GROUP_ONLINE_WORKERS";
    public static final String SHARED_POOL_FALLBACK_ONLINE_WORKERS = "SHARED_POOL_FALLBACK_ONLINE_WORKERS";
    public static final String UPSTREAM_UNMET_COUNT = "UPSTREAM_UNMET_COUNT";

    public static final String WORKFLOW_RUN_STATUS = "WORKFLOW_RUN_STATUS";
    public static final String WORKFLOW_CURRENT_NODE_CODE = "WORKFLOW_CURRENT_NODE_CODE";
    public static final String WORKFLOW_TOTAL_NODE_COUNT = "WORKFLOW_TOTAL_NODE_COUNT";
    public static final String WORKFLOW_FAILED_NODE_COUNT = "WORKFLOW_FAILED_NODE_COUNT";
    public static final String WORKFLOW_RUNNING_NODE_COUNT = "WORKFLOW_RUNNING_NODE_COUNT";
    public static final String WORKFLOW_WAITING_NODE_COUNT = "WORKFLOW_WAITING_NODE_COUNT";
    public static final String WORKFLOW_SKIPPED_NODE_COUNT = "WORKFLOW_SKIPPED_NODE_COUNT";
    public static final String WORKFLOW_FAILED_NODE_CODE = "WORKFLOW_FAILED_NODE_CODE";
    public static final String WORKFLOW_FAILED_NODE_ERROR_CODE = "WORKFLOW_FAILED_NODE_ERROR_CODE";

    public static final String DLQ_SOURCE_TYPE = "DLQ_SOURCE_TYPE";
    public static final String DLQ_REPLAY_STATUS = "DLQ_REPLAY_STATUS";
    public static final String DLQ_REPLAY_COUNT = "DLQ_REPLAY_COUNT";
    public static final String DLQ_ERROR_CLASS = "DLQ_ERROR_CLASS";
    public static final String DLQ_HAS_LAST_REPLAY_RESULT = "DLQ_HAS_LAST_REPLAY_RESULT";
    public static final String DLQ_PAYLOAD_AVAILABLE = "DLQ_PAYLOAD_AVAILABLE";

    public static final String FILE_STATUS = "FILE_STATUS";
    public static final String FILE_STORAGE_TYPE = "FILE_STORAGE_TYPE";
    public static final String FILE_BIZ_TYPE = "FILE_BIZ_TYPE";
    public static final String FILE_CHECKSUM_STATUS = "FILE_CHECKSUM_STATUS";
    public static final String FILE_DQ_REJECTED_COUNT = "FILE_DQ_REJECTED_COUNT";
    public static final String FILE_QUARANTINE_REASON_CODE = "FILE_QUARANTINE_REASON_CODE";

    public static final String CONFIG_RELEASE_STATUS = "CONFIG_RELEASE_STATUS";
    public static final String CONFIG_TYPE = "CONFIG_TYPE";
    public static final String CONFIG_VERSION_NO = "CONFIG_VERSION_NO";
    public static final String CONFIG_ACTIVATION_MODE = "CONFIG_ACTIVATION_MODE";
    public static final String CONFIG_RESTART_REQUIRED = "CONFIG_RESTART_REQUIRED";
    public static final String CONFIG_APPLY_CONFIRMATION_STATUS = "CONFIG_APPLY_CONFIRMATION_STATUS";
    public static final String CONFIG_PAYLOAD_CHANGED = "CONFIG_PAYLOAD_CHANGED";
    public static final String CONFIG_GRAY_SCOPE_CHANGED = "CONFIG_GRAY_SCOPE_CHANGED";
    public static final String CONFIG_STATUS_CHANGED = "CONFIG_STATUS_CHANGED";
    public static final String CONFIG_DRY_RUN_VALIDATION_PASSED = "CONFIG_DRY_RUN_VALIDATION_PASSED";

    public static final String DAILY_SCHEDULED_DEFINITIONS = "DAILY_SCHEDULED_DEFINITIONS";
    public static final String DAILY_UNCOVERED_DEFINITIONS = "DAILY_UNCOVERED_DEFINITIONS";
    public static final String DAILY_FAILED_JOBS = "DAILY_FAILED_JOBS";
    public static final String DAILY_RUNNING_JOBS = "DAILY_RUNNING_JOBS";
    public static final String DAILY_SLA_BREACHES = "DAILY_SLA_BREACHES";
    public static final String DAILY_OPEN_ALERTS = "DAILY_OPEN_ALERTS";
    public static final String DAILY_CRITICAL_ALERTS = "DAILY_CRITICAL_ALERTS";
    public static final String DAILY_PENDING_APPROVALS = "DAILY_PENDING_APPROVALS";
    public static final String DAILY_OFFLINE_WORKERS = "DAILY_OFFLINE_WORKERS";
    public static final String DAILY_OUTBOX_FAILURES = "DAILY_OUTBOX_FAILURES";

    private DiagnosisFactCodes() {}
}
