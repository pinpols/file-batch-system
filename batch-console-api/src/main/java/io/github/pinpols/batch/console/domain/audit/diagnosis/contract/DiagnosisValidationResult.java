package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;

/** 排序结果校验结论。 */
public record DiagnosisValidationResult(
        boolean valid, String rejectionCode, List<AllowedCheck> acceptedChecks, String fallbackReason) {

    public DiagnosisValidationResult {
        acceptedChecks = acceptedChecks == null ? List.of() : List.copyOf(acceptedChecks);
    }

    public static DiagnosisValidationResult accepted(List<AllowedCheck> acceptedChecks) {
        return new DiagnosisValidationResult(true, null, acceptedChecks, null);
    }

    public static DiagnosisValidationResult rejected(String rejectionCode, String fallbackReason) {
        return new DiagnosisValidationResult(false, rejectionCode, List.of(), fallbackReason);
    }
}
