package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.time.Instant;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackRating;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFeedbackReasonCode;

/** 诊断有效性反馈提交结果（H10）。 */
public record ConsoleAiDiagnosisFeedbackResponse(
        boolean recorded,
        String snapshotRef,
        DiagnosisFeedbackRating rating,
        DiagnosisFeedbackReasonCode reasonCode,
        Instant recordedAt) {}
