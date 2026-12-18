package io.github.pinpols.batch.console.application.audit.context;

import java.util.Set;

import io.github.pinpols.batch.common.utils.EmptyValues;

/** 对象级上下文策略共享常量与文本截断工具。 */
public final class AiObjectContextSupport {

    public static final String OBJECT_WORKFLOW_RUN = "WORKFLOW_RUN";
    public static final String OBJECT_JOB_INSTANCE = "JOB_INSTANCE";
    public static final String OBJECT_DEAD_LETTER = "DEAD_LETTER";
    public static final String ACTION_NAVIGATE = "NAVIGATE";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final int MAX_LOG_SNIPPETS = 3;
    public static final int MAX_LOG_MESSAGE_CHARS = 280;

    public static final Set<String> FAILED_STATUSES =
            Set.of("FAILED", "FAILED_DRY_RUN", "RETRYING", "TERMINATED", "CANCELLED");
    public static final Set<String> WAIT_STATUSES = Set.of("WAITING", "WAITING_DEPENDENCY");
    public static final Set<String> PENDING_STATUSES = Set.of("PENDING", "NOT_EXECUTED");
    public static final Set<String> SUCCESS_STATUSES = Set.of("SUCCESS", "SUCCESS_DRY_RUN", "SKIPPED");

    private AiObjectContextSupport() {}

    public static String truncate(String value, int maxChars) {
        if (!EmptyValues.hasText(value)) {
            return "-";
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxChars ? trimmed : trimmed.substring(0, maxChars) + "...";
    }
}
