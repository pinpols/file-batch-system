package io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge;

import java.util.List;
import java.util.Set;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisCheckCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisFindingCodes;

/**
 * 内置已审核诊断知识适用性清单（对照 {@code ai-knowledge/06-failure-root-causes.md} 与 {@code 07-cluster-stuck.md}）。
 *
 * <p>每条知识均显式声明适用条件（{@code requiredFindingCodes}）与误判反例排除条件（{@code excludedFindingCodes}），
 * 由 {@link DefaultDiagnosisKnowledgeMatcher} 在本地确定性匹配，不依赖向量检索或外部模型调用。
 */
public final class BuiltInDiagnosisKnowledgeCatalog {

    public static final String VERSION_V1 = "v1";

    public static final String KB_06_INFRASTRUCTURE = "KB-06-INFRASTRUCTURE";
    public static final String KB_06_DATA_QUALITY = "KB-06-DATA-QUALITY";
    public static final String KB_06_BUSINESS_RULE = "KB-06-BUSINESS-RULE";
    public static final String KB_06_CONFIG = "KB-06-CONFIG";
    public static final String KB_06_UPSTREAM_DELAY = "KB-06-UPSTREAM-DELAY";
    public static final String KB_06_TIMEOUT = "KB-06-TIMEOUT";
    public static final String KB_06_UNKNOWN = "KB-06-UNKNOWN";

    public static final String KB_07_NO_WORKER = "KB-07-NO-WORKER";
    public static final String KB_07_SHARED_POOL_FALLBACK = "KB-07-SHARED-POOL-FALLBACK";
    public static final String KB_07_EXPIRED_LEASE = "KB-07-EXPIRED-LEASE";
    public static final String KB_07_OUTBOX_BACKLOG = "KB-07-OUTBOX-BACKLOG";
    public static final String KB_07_OUTBOX_FAILED = "KB-07-OUTBOX-FAILED";
    public static final String KB_07_TERMINAL_ACTIVE_CHILDREN = "KB-07-TERMINAL-ACTIVE-CHILDREN";
    public static final String KB_07_UPSTREAM_DEPENDENCY = "KB-07-UPSTREAM-DEPENDENCY";

    public static final String KB_08_WORKFLOW_FAILED = "KB-08-WORKFLOW-FAILED";
    public static final String KB_08_WORKFLOW_PAUSED = "KB-08-WORKFLOW-PAUSED";
    public static final String KB_08_WORKFLOW_WAITING = "KB-08-WORKFLOW-WAITING";

    public static final String KB_09_DLQ_GIVE_UP = "KB-09-DLQ-GIVE-UP";
    public static final String KB_09_DLQ_PENDING = "KB-09-DLQ-PENDING";
    public static final String KB_09_DLQ_REPLAYING = "KB-09-DLQ-REPLAYING";

    public static final String KB_10_FILE_CHECKSUM = "KB-10-FILE-CHECKSUM";
    public static final String KB_10_FILE_DQ_VIOLATION = "KB-10-FILE-DQ-VIOLATION";
    public static final String KB_10_FILE_QUARANTINED = "KB-10-FILE-QUARANTINED";

    private static final Set<String> FAILED_ANTI_EXAMPLES = Set.of(
            DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS,
            DiagnosisFindingCodes.INSTANCE_NOT_IN_FAILED_STATUS,
            DiagnosisFindingCodes.FACT_CONFLICT_DETECTED);

    private static final Set<String> STUCK_ANTI_EXAMPLES = Set.of(
            DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS,
            DiagnosisFindingCodes.INSTANCE_ALREADY_TERMINAL,
            DiagnosisFindingCodes.FACT_CONFLICT_DETECTED);

    private static final List<KnowledgeApplicabilityEntry> ENTRIES = List.of(
            new KnowledgeApplicabilityEntry(
                    KB_06_INFRASTRUCTURE,
                    VERSION_V1,
                    "06-failure-root-causes.md#infrastructure",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_INFRASTRUCTURE),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.CHECK_DOWNSTREAM_INFRA_HEALTH,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_DATA_QUALITY,
                    VERSION_V1,
                    "06-failure-root-causes.md#data-quality",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_DATA_QUALITY),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.INSPECT_DATA_QUALITY_VIOLATIONS,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_BUSINESS_RULE,
                    VERSION_V1,
                    "06-failure-root-causes.md#business-rule",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_BUSINESS_RULE),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.INSPECT_BUSINESS_RULE_REJECTION,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_CONFIG,
                    VERSION_V1,
                    "06-failure-root-causes.md#config",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_CONFIG),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.VERIFY_JOB_AND_CHANNEL_CONFIG,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_UPSTREAM_DELAY,
                    VERSION_V1,
                    "06-failure-root-causes.md#upstream-delay",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_UPSTREAM_DELAY),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.CHECK_UPSTREAM_DEPENDENCIES,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_TIMEOUT,
                    VERSION_V1,
                    "06-failure-root-causes.md#timeout",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_TIMEOUT),
                    FAILED_ANTI_EXAMPLES,
                    List.of(
                            DiagnosisCheckCodes.CHECK_TIMEOUT_AND_WORKER_HEALTH,
                            DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_06_UNKNOWN,
                    VERSION_V1,
                    "06-failure-root-causes.md#unknown",
                    DiagnosisScenario.JOB_FAILED,
                    Set.of(DiagnosisFindingCodes.FAILURE_CLASS_EXPLICIT_UNKNOWN),
                    FAILED_ANTI_EXAMPLES,
                    List.of(DiagnosisCheckCodes.INSPECT_EXECUTION_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_07_NO_WORKER,
                    VERSION_V1,
                    "07-cluster-stuck.md#worker-group",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(
                            DiagnosisFindingCodes.NO_ONLINE_WORKER_FOR_GROUP,
                            DiagnosisFindingCodes.NO_ELIGIBLE_WORKER_CONFIRMED),
                    Set.of(
                            DiagnosisFindingCodes.SHARED_POOL_FALLBACK_AVAILABLE,
                            DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS,
                            DiagnosisFindingCodes.INSTANCE_ALREADY_TERMINAL,
                            DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_WORKER_GROUP_CAPACITY)),
            new KnowledgeApplicabilityEntry(
                    KB_07_SHARED_POOL_FALLBACK,
                    VERSION_V1,
                    "07-cluster-stuck.md#worker-group-shared-fallback",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(
                            DiagnosisFindingCodes.NO_ONLINE_WORKER_FOR_GROUP,
                            DiagnosisFindingCodes.SHARED_POOL_FALLBACK_AVAILABLE),
                    STUCK_ANTI_EXAMPLES,
                    List.of(DiagnosisCheckCodes.CHECK_SHARED_POOL_ROUTING)),
            new KnowledgeApplicabilityEntry(
                    KB_07_EXPIRED_LEASE,
                    VERSION_V1,
                    "07-cluster-stuck.md#worker-lease",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(DiagnosisFindingCodes.EXPIRED_TASK_LEASES_DETECTED),
                    STUCK_ANTI_EXAMPLES,
                    List.of(DiagnosisCheckCodes.CHECK_EXPIRED_TASK_LEASES)),
            new KnowledgeApplicabilityEntry(
                    KB_07_OUTBOX_BACKLOG,
                    VERSION_V1,
                    "07-cluster-stuck.md#outbox",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(DiagnosisFindingCodes.OUTBOX_PENDING_BACKLOG),
                    STUCK_ANTI_EXAMPLES,
                    List.of(DiagnosisCheckCodes.CHECK_OUTBOX_BACKLOG)),
            new KnowledgeApplicabilityEntry(
                    KB_07_OUTBOX_FAILED,
                    VERSION_V1,
                    "07-cluster-stuck.md#outbox-failed",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(DiagnosisFindingCodes.OUTBOX_DELIVERY_FAILED),
                    Set.of(DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS, DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_OUTBOX_DELIVERY_STATUS)),
            new KnowledgeApplicabilityEntry(
                    KB_07_TERMINAL_ACTIVE_CHILDREN,
                    VERSION_V1,
                    "07-cluster-stuck.md#terminal-children",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(DiagnosisFindingCodes.TERMINAL_INSTANCE_HAS_ACTIVE_CHILDREN),
                    Set.of(DiagnosisFindingCodes.NEWER_ATTEMPT_EXISTS, DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_TERMINAL_ACTIVE_CHILDREN)),
            new KnowledgeApplicabilityEntry(
                    KB_07_UPSTREAM_DEPENDENCY,
                    VERSION_V1,
                    "07-cluster-stuck.md#upstream-dependency",
                    DiagnosisScenario.JOB_STUCK,
                    Set.of(DiagnosisFindingCodes.UPSTREAM_DEPENDENCY_UNMET),
                    STUCK_ANTI_EXAMPLES,
                    List.of(DiagnosisCheckCodes.CHECK_UPSTREAM_DEPENDENCIES)),
            new KnowledgeApplicabilityEntry(
                    KB_08_WORKFLOW_FAILED,
                    VERSION_V1,
                    "08-workflow-run.md#failed-node",
                    DiagnosisScenario.WORKFLOW_RUN,
                    Set.of(DiagnosisFindingCodes.WORKFLOW_RUN_FAILED),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.INSPECT_WORKFLOW_FAILED_NODES,
                            DiagnosisCheckCodes.INSPECT_WORKFLOW_NODE_JOB_INSTANCE)),
            new KnowledgeApplicabilityEntry(
                    KB_08_WORKFLOW_PAUSED,
                    VERSION_V1,
                    "08-workflow-run.md#paused-gate",
                    DiagnosisScenario.WORKFLOW_RUN,
                    Set.of(DiagnosisFindingCodes.WORKFLOW_RUN_PAUSED),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_WORKFLOW_PAUSE_OR_GATE)),
            new KnowledgeApplicabilityEntry(
                    KB_08_WORKFLOW_WAITING,
                    VERSION_V1,
                    "08-workflow-run.md#waiting-nodes",
                    DiagnosisScenario.WORKFLOW_RUN,
                    Set.of(DiagnosisFindingCodes.WORKFLOW_NODES_WAITING),
                    Set.of(DiagnosisFindingCodes.WORKFLOW_RUN_FAILED, DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_WORKFLOW_PAUSE_OR_GATE)),
            new KnowledgeApplicabilityEntry(
                    KB_09_DLQ_GIVE_UP,
                    VERSION_V1,
                    "09-dead-letter.md#give-up",
                    DiagnosisScenario.DEAD_LETTER,
                    Set.of(DiagnosisFindingCodes.DLQ_REPLAY_GIVE_UP),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION,
                            DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PREREQUISITES)),
            new KnowledgeApplicabilityEntry(
                    KB_09_DLQ_PENDING,
                    VERSION_V1,
                    "09-dead-letter.md#pending-replay",
                    DiagnosisScenario.DEAD_LETTER,
                    Set.of(DiagnosisFindingCodes.DLQ_PENDING_REPLAY),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PREREQUISITES,
                            DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION)),
            new KnowledgeApplicabilityEntry(
                    KB_09_DLQ_REPLAYING,
                    VERSION_V1,
                    "09-dead-letter.md#replaying",
                    DiagnosisScenario.DEAD_LETTER,
                    Set.of(DiagnosisFindingCodes.DLQ_REPLAY_IN_PROGRESS),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(DiagnosisCheckCodes.CHECK_DLQ_REPLAY_PROGRESS)),
            new KnowledgeApplicabilityEntry(
                    KB_10_FILE_CHECKSUM,
                    VERSION_V1,
                    "10-file-pipeline.md#checksum-mismatch",
                    DiagnosisScenario.FILE_PIPELINE,
                    Set.of(DiagnosisFindingCodes.FILE_CHECKSUM_MISMATCH),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.VERIFY_FILE_CHECKSUM_AND_ARRIVAL,
                            DiagnosisCheckCodes.INSPECT_FILE_PIPELINE_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_10_FILE_DQ_VIOLATION,
                    VERSION_V1,
                    "10-file-pipeline.md#dq-violations",
                    DiagnosisScenario.FILE_PIPELINE,
                    Set.of(DiagnosisFindingCodes.FILE_DQ_VIOLATIONS_PRESENT),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.INSPECT_FILE_DQ_VIOLATIONS,
                            DiagnosisCheckCodes.INSPECT_FILE_PIPELINE_LOGS)),
            new KnowledgeApplicabilityEntry(
                    KB_10_FILE_QUARANTINED,
                    VERSION_V1,
                    "10-file-pipeline.md#quarantined",
                    DiagnosisScenario.FILE_PIPELINE,
                    Set.of(DiagnosisFindingCodes.FILE_QUARANTINED),
                    Set.of(DiagnosisFindingCodes.FACT_CONFLICT_DETECTED),
                    List.of(
                            DiagnosisCheckCodes.INSPECT_FILE_DQ_VIOLATIONS,
                            DiagnosisCheckCodes.VERIFY_FILE_CHECKSUM_AND_ARRIVAL)));

    private BuiltInDiagnosisKnowledgeCatalog() {}

    public static List<KnowledgeApplicabilityEntry> entries() {
        return ENTRIES;
    }

    public static DiagnosisKnowledgeMatcher defaultMatcher() {
        return new DefaultDiagnosisKnowledgeMatcher(ENTRIES);
    }
}
