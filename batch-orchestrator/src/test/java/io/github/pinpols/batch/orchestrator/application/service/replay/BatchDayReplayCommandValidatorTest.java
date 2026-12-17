package io.github.pinpols.batch.orchestrator.application.service.replay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.config.BatchDayDryRunProperties;

@DisplayName("批量日重放命令校验器: 必填字段、模式枚举、干跑开关与容量边界")
class BatchDayReplayCommandValidatorTest {

    @Test
    @DisplayName("校验非法输入并覆盖所有枚举与干跑容量拒绝分支")
    void shouldValidateAndNormalizeReplayCommands() {
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.validateCommand(null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.normalizeScope("BAD"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.normalizeExecutionMode("BAD"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.normalizeCandidateSource("BAD"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() ->
                        BatchDayReplayCommandValidator.normalizeConfigVersionPolicy("USE_SPECIFIED_VERSION", null))
                .isInstanceOf(BizException.class);

        BatchDayDryRunProperties dryRunProps = new BatchDayDryRunProperties();
        dryRunProps.setEnabled(false);
        dryRunProps.setMaxActiveEntries(5);

        assertThatThrownBy(() -> BatchDayReplayCommandValidator.validateModeContract(
                        dryRunProps, "ALL", "REPLAY", "SCHEDULE_PLAN", true))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.validateModeContract(
                        dryRunProps, "ALL", "DRY_RUN", "EXISTING_INSTANCES", true))
                .isInstanceOf(BizException.class);
        dryRunProps.setEnabled(true);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.validateModeContract(
                        dryRunProps, "OUTPUTS_ONLY", "DRY_RUN", "EXISTING_INSTANCES", true))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> BatchDayReplayCommandValidator.enforceDryRunCapacity(dryRunProps, "DRY_RUN", 6))
                .isInstanceOf(BizException.class);

        BatchDayReplaySubmitCommand cmd = BatchDayReplaySubmitCommand.builder()
                .tenantId("t1")
                .calendarCode("CAL")
                .bizDate(LocalDate.of(2026, 12, 17))
                .scope("ALL")
                .executionMode("DRY_RUN")
                .candidateSource("EXISTING_INSTANCES")
                .reason("reason")
                .requestedBy("op")
                .build();
        assertThat(BatchDayReplayCommandValidator.resolveResultPolicy(cmd, "DRY_RUN"))
                .isEqualTo("DRY_RUN_ONLY");
    }
}
