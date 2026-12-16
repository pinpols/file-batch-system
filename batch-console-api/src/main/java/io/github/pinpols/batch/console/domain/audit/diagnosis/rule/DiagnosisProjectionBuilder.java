package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;

/**
 * 最小外发投影构造器（纯 Java）。
 *
 * <p>负责将服务端 {@link EvidenceSnapshot} 裁剪为可交给推理适配器的 {@link RedactedDiagnosisProjection}：
 *
 * <ul>
 *   <li>直接省略 {@link FactAvailability#UNAUTHORIZED} 事实，防止通过缺失描述反推对象存在。
 *   <li>仅允许白名单内的事实码外发；未知事实码默认拒绝。
 *   <li>对事实取值实行白名单校验与脱敏，防止真实业务实例 ID、账号、流水号或自由文本经错误码/步骤编码外泄。
 *   <li>仅当 {@link FactAvailability#KNOWN} 时携带标量值；非 {@code KNOWN} 状态强制置空值，防止缺测填零。
 * </ul>
 */
public final class DiagnosisProjectionBuilder {

    public static final String REDACTED_CODE = "REDACTED_CODE";
    public static final String REDACTED_STEP_REF = "STEP_REF";

    private static final Pattern SAFE_INT_PATTERN = Pattern.compile("^-?[0-9]{1,12}$");
    private static final Pattern SAFE_ENUM_TOKEN = Pattern.compile("^[A-Z][A-Z0-9_]{0,39}$");

    private static final Set<String> ALLOWED_FAILURE_CLASSES = Set.of(
            "INFRASTRUCTURE",
            "DATA_QUALITY",
            "BUSINESS_RULE",
            "CONFIG",
            "UPSTREAM_DELAY",
            "TIMEOUT",
            "UNKNOWN",
            "UNCLASSIFIED");

    /** 批准外发给模型的平台标准错误分类码白名单；未列入的自定义内部业务错误码一律脱敏。 */
    private static final Set<String> ALLOWED_ERROR_CODES = Set.of(
            "TIMEOUT",
            "TASK_TIMEOUT",
            "CONNECTION_TIMEOUT",
            "DEPENDENCY_UNMET",
            "SCHEMA_MISMATCH",
            "CHECKSUM_MISMATCH",
            "PERMISSION_DENIED",
            "RESOURCE_EXHAUSTED",
            "OUT_OF_MEMORY",
            "CONFIG_INVALID",
            "FILE_NOT_FOUND",
            "TRANSIENT_IO_ERROR",
            "LOCK_CONFLICT",
            "DEADLOCK",
            "TASK_LEASE_EXPIRED",
            "ERR_TIMEOUT",
            "ERR_IO",
            "ERR_CONFIG",
            "ERR_DEPENDENCY");

    private static final String REDACTED_NODE_REF = "NODE_REF";

    private static final Set<String> NUMERIC_FACT_CODES = Set.of(
            DiagnosisFactCodes.CURRENT_ATTEMPT_NO,
            DiagnosisFactCodes.READY_TASK_COUNT,
            DiagnosisFactCodes.RUNNING_TASK_COUNT,
            DiagnosisFactCodes.FAILED_TASK_COUNT,
            DiagnosisFactCodes.EXPIRED_LEASE_COUNT,
            DiagnosisFactCodes.OUTBOX_PENDING_COUNT,
            DiagnosisFactCodes.OUTBOX_FAILED_COUNT,
            DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS,
            DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS,
            DiagnosisFactCodes.UPSTREAM_UNMET_COUNT,
            DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_SKIPPED_NODE_COUNT,
            DiagnosisFactCodes.DLQ_REPLAY_COUNT,
            DiagnosisFactCodes.FILE_DQ_REJECTED_COUNT,
            DiagnosisFactCodes.CONFIG_VERSION_NO,
            DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS,
            DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS,
            DiagnosisFactCodes.DAILY_FAILED_JOBS,
            DiagnosisFactCodes.DAILY_RUNNING_JOBS,
            DiagnosisFactCodes.DAILY_SLA_BREACHES,
            DiagnosisFactCodes.DAILY_OPEN_ALERTS,
            DiagnosisFactCodes.DAILY_CRITICAL_ALERTS,
            DiagnosisFactCodes.DAILY_PENDING_APPROVALS,
            DiagnosisFactCodes.DAILY_OFFLINE_WORKERS,
            DiagnosisFactCodes.DAILY_OUTBOX_FAILURES);

    private static final Set<String> BOOLEAN_FACT_CODES = Set.of(
            DiagnosisFactCodes.HAS_NEWER_ATTEMPT,
            DiagnosisFactCodes.DLQ_HAS_LAST_REPLAY_RESULT,
            DiagnosisFactCodes.DLQ_PAYLOAD_AVAILABLE,
            DiagnosisFactCodes.CONFIG_RESTART_REQUIRED,
            DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED,
            DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED,
            DiagnosisFactCodes.CONFIG_STATUS_CHANGED,
            DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED);

    private static final Set<String> ENUM_TOKEN_FACT_CODES = Set.of(
            DiagnosisFactCodes.INSTANCE_STATUS,
            DiagnosisFactCodes.WORKFLOW_RUN_STATUS,
            DiagnosisFactCodes.DLQ_SOURCE_TYPE,
            DiagnosisFactCodes.DLQ_REPLAY_STATUS,
            DiagnosisFactCodes.FILE_STATUS,
            DiagnosisFactCodes.FILE_STORAGE_TYPE,
            DiagnosisFactCodes.FILE_CHECKSUM_STATUS,
            DiagnosisFactCodes.CONFIG_RELEASE_STATUS,
            DiagnosisFactCodes.CONFIG_TYPE,
            DiagnosisFactCodes.CONFIG_ACTIVATION_MODE,
            DiagnosisFactCodes.CONFIG_APPLY_CONFIRMATION_STATUS);

    private static final Set<String> ALLOWED_FACT_CODES = Set.of(
            DiagnosisFactCodes.INSTANCE_STATUS,
            DiagnosisFactCodes.CURRENT_ATTEMPT_NO,
            DiagnosisFactCodes.FAILURE_CLASS,
            DiagnosisFactCodes.ERROR_CODE,
            DiagnosisFactCodes.FAILED_STEP_CODE,
            DiagnosisFactCodes.HAS_NEWER_ATTEMPT,
            DiagnosisFactCodes.READY_TASK_COUNT,
            DiagnosisFactCodes.RUNNING_TASK_COUNT,
            DiagnosisFactCodes.FAILED_TASK_COUNT,
            DiagnosisFactCodes.EXPIRED_LEASE_COUNT,
            DiagnosisFactCodes.OUTBOX_PENDING_COUNT,
            DiagnosisFactCodes.OUTBOX_FAILED_COUNT,
            DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS,
            DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS,
            DiagnosisFactCodes.UPSTREAM_UNMET_COUNT,
            DiagnosisFactCodes.WORKFLOW_RUN_STATUS,
            DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE,
            DiagnosisFactCodes.WORKFLOW_TOTAL_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_FAILED_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_RUNNING_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_WAITING_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_SKIPPED_NODE_COUNT,
            DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE,
            DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE,
            DiagnosisFactCodes.DLQ_SOURCE_TYPE,
            DiagnosisFactCodes.DLQ_REPLAY_STATUS,
            DiagnosisFactCodes.DLQ_REPLAY_COUNT,
            DiagnosisFactCodes.DLQ_ERROR_CLASS,
            DiagnosisFactCodes.DLQ_HAS_LAST_REPLAY_RESULT,
            DiagnosisFactCodes.DLQ_PAYLOAD_AVAILABLE,
            DiagnosisFactCodes.FILE_STATUS,
            DiagnosisFactCodes.FILE_STORAGE_TYPE,
            DiagnosisFactCodes.FILE_BIZ_TYPE,
            DiagnosisFactCodes.FILE_CHECKSUM_STATUS,
            DiagnosisFactCodes.FILE_DQ_REJECTED_COUNT,
            DiagnosisFactCodes.FILE_QUARANTINE_REASON_CODE,
            DiagnosisFactCodes.CONFIG_RELEASE_STATUS,
            DiagnosisFactCodes.CONFIG_TYPE,
            DiagnosisFactCodes.CONFIG_VERSION_NO,
            DiagnosisFactCodes.CONFIG_ACTIVATION_MODE,
            DiagnosisFactCodes.CONFIG_RESTART_REQUIRED,
            DiagnosisFactCodes.CONFIG_APPLY_CONFIRMATION_STATUS,
            DiagnosisFactCodes.CONFIG_PAYLOAD_CHANGED,
            DiagnosisFactCodes.CONFIG_GRAY_SCOPE_CHANGED,
            DiagnosisFactCodes.CONFIG_STATUS_CHANGED,
            DiagnosisFactCodes.CONFIG_DRY_RUN_VALIDATION_PASSED,
            DiagnosisFactCodes.DAILY_SCHEDULED_DEFINITIONS,
            DiagnosisFactCodes.DAILY_UNCOVERED_DEFINITIONS,
            DiagnosisFactCodes.DAILY_FAILED_JOBS,
            DiagnosisFactCodes.DAILY_RUNNING_JOBS,
            DiagnosisFactCodes.DAILY_SLA_BREACHES,
            DiagnosisFactCodes.DAILY_OPEN_ALERTS,
            DiagnosisFactCodes.DAILY_CRITICAL_ALERTS,
            DiagnosisFactCodes.DAILY_PENDING_APPROVALS,
            DiagnosisFactCodes.DAILY_OFFLINE_WORKERS,
            DiagnosisFactCodes.DAILY_OUTBOX_FAILURES);

    public RedactedDiagnosisProjection build(EvidenceSnapshot snapshot, List<String> matchedKnowledgeRefs) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        List<RedactedDiagnosisProjection.ProjectedFact> projectedFacts = snapshot.facts().stream()
                .filter(fact -> fact.availability() != FactAvailability.UNAUTHORIZED)
                .filter(fact -> ALLOWED_FACT_CODES.contains(fact.code()))
                .map(DiagnosisProjectionBuilder::toProjectedFact)
                .toList();
        return new RedactedDiagnosisProjection(
                snapshot.schemaVersion(),
                snapshot.scenario(),
                snapshot.snapshotRef(),
                projectedFacts,
                snapshot.findings(),
                snapshot.allowedChecks(),
                matchedKnowledgeRefs);
    }

    private static RedactedDiagnosisProjection.ProjectedFact toProjectedFact(EvidenceFact fact) {
        String safeValue = fact.isKnown() ? sanitizeKnownValue(fact.code(), fact.value()) : null;
        return new RedactedDiagnosisProjection.ProjectedFact(fact.id(), fact.code(), fact.availability(), safeValue);
    }

    private static String sanitizeKnownValue(String code, String rawValue) {
        if (rawValue == null) {
            return null;
        }
        String trimmed = rawValue.trim();
        if (trimmed.isEmpty()) { // empty-check: allow - pure Java diagnosis kernel without EmptyValues dependency
            return null;
        }
        if (NUMERIC_FACT_CODES.contains(code)) {
            return SAFE_INT_PATTERN.matcher(trimmed).matches() ? trimmed : null;
        }
        if (BOOLEAN_FACT_CODES.contains(code)) {
            String lower = trimmed.toLowerCase(Locale.ROOT);
            return ("true".equals(lower) || "false".equals(lower)) ? lower : null;
        }
        if (ENUM_TOKEN_FACT_CODES.contains(code)) {
            String upper = trimmed.toUpperCase(Locale.ROOT);
            return SAFE_ENUM_TOKEN.matcher(upper).matches() ? upper : null;
        }
        if (DiagnosisFactCodes.FAILURE_CLASS.equals(code)) {
            String upper = trimmed.toUpperCase(Locale.ROOT);
            return ALLOWED_FAILURE_CLASSES.contains(upper) ? upper : REDACTED_CODE;
        }
        if (DiagnosisFactCodes.ERROR_CODE.equals(code)
                || DiagnosisFactCodes.WORKFLOW_FAILED_NODE_ERROR_CODE.equals(code)
                || DiagnosisFactCodes.FILE_QUARANTINE_REASON_CODE.equals(code)) {
            String upper = trimmed.toUpperCase(Locale.ROOT);
            return ALLOWED_ERROR_CODES.contains(upper) ? upper : REDACTED_CODE;
        }
        if (DiagnosisFactCodes.DLQ_ERROR_CLASS.equals(code) || DiagnosisFactCodes.FILE_BIZ_TYPE.equals(code)) {
            // 内部业务分类或异常类名不原样外发给外部模型，统一折叠为受控占位码。
            return REDACTED_CODE;
        }
        if (DiagnosisFactCodes.FAILED_STEP_CODE.equals(code)) {
            // 真实内部业务步骤编码不外发给外部模型，统一折叠为请求内代号。
            return REDACTED_STEP_REF;
        }
        if (DiagnosisFactCodes.WORKFLOW_CURRENT_NODE_CODE.equals(code)
                || DiagnosisFactCodes.WORKFLOW_FAILED_NODE_CODE.equals(code)) {
            // 真实内部业务节点编码不外发给外部模型，统一折叠为请求内代号。
            return REDACTED_NODE_REF;
        }
        return null;
    }
}
