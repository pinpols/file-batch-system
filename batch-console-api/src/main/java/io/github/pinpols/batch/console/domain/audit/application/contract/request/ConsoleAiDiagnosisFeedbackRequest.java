package io.github.pinpols.batch.console.domain.audit.application.contract.request;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackRating;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackReasonCode;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 诊断有效性反馈提交请求（H10）。
 *
 * <p>仅接受受控枚举与脱敏快照引用，严格禁止自由文本，避免业务原文经反馈通道泄露。
 */
public record ConsoleAiDiagnosisFeedbackRequest(
        @NotNull DiagnosisScenario scenario,
        @NotNull DiagnosisTargetType targetType,
        @NotBlank @Pattern(regexp = "^S-[0-9a-f]{12}$") String snapshotRef,
        @NotNull DiagnosisFeedbackRating rating,
        @NotNull DiagnosisFeedbackReasonCode reasonCode,
        boolean modelInvoked,
        boolean degraded) {}
