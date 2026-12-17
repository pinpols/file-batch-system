package io.github.pinpols.batch.orchestrator.application.service.replay;

import java.util.Locale;

import io.github.pinpols.batch.common.enums.BatchDayReplayCandidateSource;
import io.github.pinpols.batch.common.enums.BatchDayReplayExecutionMode;
import io.github.pinpols.batch.common.enums.BatchDayReplayScope;
import io.github.pinpols.batch.common.enums.ConfigVersionPolicy;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.ResultVersionPolicy;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.config.BatchDayDryRunProperties;

/**
 * 批量日重放命令校验、模式规范化与干跑容量守卫。
 *
 * <p>从 {@link BatchDayReplayService} 拆离纯输入契约校验，保持主编排类聚焦于会话事务与条目物化。
 */
final class BatchDayReplayCommandValidator {

    private BatchDayReplayCommandValidator() {}

    static void validateCommand(BatchDayReplaySubmitCommand command) {
        boolean invalid = command == null
                || !EmptyValues.hasText(command.tenantId())
                || !EmptyValues.hasText(command.calendarCode())
                || command.bizDate() == null
                || !EmptyValues.hasText(command.scope())
                || !EmptyValues.hasText(command.reason())
                || !EmptyValues.hasText(command.requestedBy());
        if (invalid) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.invalid_argument");
        }
    }

    static String normalizeScope(String scope) {
        String upper = scope.trim().toUpperCase(Locale.ROOT);
        if (BatchDayReplayScope.fromCodeOrNull(upper) == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.invalid_scope");
        }
        return upper;
    }

    static String normalizeExecutionMode(String value) {
        String normalized = defaultIfBlank(value, BatchDayReplayExecutionMode.REPLAY.code())
                .trim()
                .toUpperCase(Locale.ROOT);
        if (BatchDayReplayExecutionMode.fromCodeOrNull(normalized) == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.invalid_execution_mode");
        }
        return normalized;
    }

    static String normalizeCandidateSource(String value) {
        String normalized = defaultIfBlank(value, BatchDayReplayCandidateSource.EXISTING_INSTANCES.code())
                .trim()
                .toUpperCase(Locale.ROOT);
        if (BatchDayReplayCandidateSource.fromCodeOrNull(normalized) == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.invalid_candidate_source");
        }
        return normalized;
    }

    static String normalizeConfigVersionPolicy(String value, Integer configVersion) {
        String requested = defaultIfBlank(value, ConfigVersionPolicy.USE_ORIGINAL_CONFIG.code());
        ConfigVersionPolicy policy = ConfigVersionPolicy.fromCodeOrNull(requested);
        boolean invalid =
                policy == null || (policy == ConfigVersionPolicy.USE_SPECIFIED_VERSION && configVersion == null);
        if (invalid) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.invalid_argument");
        }
        return policy.code();
    }

    static void validateModeContract(
            BatchDayDryRunProperties dryRunProperties,
            String scope,
            String executionMode,
            String candidateSource,
            boolean requireEnabled) {
        boolean dryRun = BatchDayReplayExecutionMode.DRY_RUN.code().equals(executionMode);
        if (!dryRun && !BatchDayReplayCandidateSource.EXISTING_INSTANCES.code().equals(candidateSource)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.schedule_plan_requires_dry_run");
        }
        if (!dryRun) {
            return;
        }
        if (requireEnabled && !dryRunProperties.isEnabled()) {
            throw BizException.of(ResultCode.FORBIDDEN, "error.batch_day_replay.dry_run_disabled");
        }
        if (BatchDayReplayScope.OUTPUTS_ONLY.code().equals(scope)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.dry_run_outputs_only_forbidden");
        }
    }

    static void enforceDryRunCapacity(BatchDayDryRunProperties dryRunProperties, String executionMode, int entryCount) {
        if (!BatchDayReplayExecutionMode.DRY_RUN.code().equals(executionMode)) {
            return;
        }
        int limit = Math.max(1, dryRunProperties.getMaxActiveEntries());
        if (entryCount > limit) {
            throw BizException.of(
                    ResultCode.INVALID_ARGUMENT, "error.batch_day_replay.dry_run_capacity_exceeded", entryCount, limit);
        }
    }

    static String resolveResultPolicy(BatchDayReplaySubmitCommand command, String executionMode) {
        if (BatchDayReplayExecutionMode.DRY_RUN.code().equals(executionMode)) {
            return ResultVersionPolicy.DRY_RUN_ONLY.code();
        }
        return defaultIfBlank(command.resultPolicy(), ResultVersionPolicy.CREATE_NEW_VERSION.code());
    }

    private static String defaultIfBlank(String value, String defaultValue) {
        return EmptyValues.hasText(value) ? value.trim() : defaultValue;
    }
}
