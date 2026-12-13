package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

/** 确定性规则引擎产出的受控发现代码。 */
public final class DiagnosisFindingCodes {

    public static final String FACT_CONFLICT_DETECTED = "FACT_CONFLICT_DETECTED";
    public static final String STALE_EVIDENCE_DETECTED = "STALE_EVIDENCE_DETECTED";
    public static final String NEWER_ATTEMPT_EXISTS = "NEWER_ATTEMPT_EXISTS";
    public static final String INSTANCE_NOT_IN_FAILED_STATUS = "INSTANCE_NOT_IN_FAILED_STATUS";
    public static final String INSTANCE_ALREADY_TERMINAL = "INSTANCE_ALREADY_TERMINAL";
    public static final String SCENARIO_NOT_ENABLED = "SCENARIO_NOT_ENABLED";
    public static final String INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE";

    public static final String FAILURE_CLASS_INFRASTRUCTURE = "FAILURE_CLASS_INFRASTRUCTURE";
    public static final String FAILURE_CLASS_DATA_QUALITY = "FAILURE_CLASS_DATA_QUALITY";
    public static final String FAILURE_CLASS_BUSINESS_RULE = "FAILURE_CLASS_BUSINESS_RULE";
    public static final String FAILURE_CLASS_CONFIG = "FAILURE_CLASS_CONFIG";
    public static final String FAILURE_CLASS_UPSTREAM_DELAY = "FAILURE_CLASS_UPSTREAM_DELAY";
    public static final String FAILURE_CLASS_TIMEOUT = "FAILURE_CLASS_TIMEOUT";
    public static final String FAILURE_CLASS_EXPLICIT_UNKNOWN = "FAILURE_CLASS_EXPLICIT_UNKNOWN";
    public static final String FAILURE_CLASS_UNRECOGNIZED = "FAILURE_CLASS_UNRECOGNIZED";
    public static final String FAILURE_CLASS_UNAVAILABLE = "FAILURE_CLASS_UNAVAILABLE";

    public static final String ERROR_CODE_RECORDED = "ERROR_CODE_RECORDED";
    public static final String FAILED_STEP_IDENTIFIED = "FAILED_STEP_IDENTIFIED";
    public static final String FAILED_TASKS_PRESENT = "FAILED_TASKS_PRESENT";
    public static final String REPEATED_ATTEMPT_FAILURE = "REPEATED_ATTEMPT_FAILURE";

    public static final String TERMINAL_INSTANCE_HAS_ACTIVE_CHILDREN = "TERMINAL_INSTANCE_HAS_ACTIVE_CHILDREN";
    public static final String UPSTREAM_DEPENDENCY_UNMET = "UPSTREAM_DEPENDENCY_UNMET";
    public static final String NO_ONLINE_WORKER_FOR_GROUP = "NO_ONLINE_WORKER_FOR_GROUP";
    public static final String SHARED_POOL_FALLBACK_AVAILABLE = "SHARED_POOL_FALLBACK_AVAILABLE";
    public static final String NO_ELIGIBLE_WORKER_CONFIRMED = "NO_ELIGIBLE_WORKER_CONFIRMED";
    public static final String SHARED_POOL_FALLBACK_UNVERIFIED = "SHARED_POOL_FALLBACK_UNVERIFIED";
    public static final String WORKER_AVAILABILITY_UNVERIFIED = "WORKER_AVAILABILITY_UNVERIFIED";
    public static final String EXPIRED_TASK_LEASES_DETECTED = "EXPIRED_TASK_LEASES_DETECTED";
    public static final String OUTBOX_PENDING_BACKLOG = "OUTBOX_PENDING_BACKLOG";
    public static final String OUTBOX_DELIVERY_FAILED = "OUTBOX_DELIVERY_FAILED";
    public static final String READY_TASKS_WAITING = "READY_TASKS_WAITING";
    public static final String TASKS_CURRENTLY_RUNNING = "TASKS_CURRENTLY_RUNNING";

    public static final String WORKFLOW_RUN_FAILED = "WORKFLOW_RUN_FAILED";
    public static final String WORKFLOW_FAILED_NODES_PRESENT = "WORKFLOW_FAILED_NODES_PRESENT";
    public static final String WORKFLOW_NODE_ERROR_CODE_RECORDED = "WORKFLOW_NODE_ERROR_CODE_RECORDED";
    public static final String WORKFLOW_RUN_PAUSED = "WORKFLOW_RUN_PAUSED";
    public static final String WORKFLOW_NODES_WAITING = "WORKFLOW_NODES_WAITING";
    public static final String WORKFLOW_NODES_RUNNING = "WORKFLOW_NODES_RUNNING";
    public static final String WORKFLOW_RUN_ALREADY_TERMINAL = "WORKFLOW_RUN_ALREADY_TERMINAL";

    public static final String DLQ_PENDING_REPLAY = "DLQ_PENDING_REPLAY";
    public static final String DLQ_REPLAY_IN_PROGRESS = "DLQ_REPLAY_IN_PROGRESS";
    public static final String DLQ_REPLAY_GIVE_UP = "DLQ_REPLAY_GIVE_UP";
    public static final String DLQ_REPLAY_ALREADY_SUCCEEDED = "DLQ_REPLAY_ALREADY_SUCCEEDED";
    public static final String DLQ_REPEATED_REPLAY_ATTEMPTS = "DLQ_REPEATED_REPLAY_ATTEMPTS";

    public static final String FILE_PIPELINE_FAILED = "FILE_PIPELINE_FAILED";
    public static final String FILE_CHECKSUM_MISMATCH = "FILE_CHECKSUM_MISMATCH";
    public static final String FILE_DQ_VIOLATIONS_PRESENT = "FILE_DQ_VIOLATIONS_PRESENT";
    public static final String FILE_QUARANTINED = "FILE_QUARANTINED";
    public static final String FILE_STILL_PROCESSING = "FILE_STILL_PROCESSING";

    private DiagnosisFindingCodes() {}
}
