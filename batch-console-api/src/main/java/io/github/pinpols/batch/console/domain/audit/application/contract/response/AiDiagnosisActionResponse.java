package io.github.pinpols.batch.console.domain.audit.application.contract.response;

/** 服务端基于实态诊断生成的下一步动作（业务页直达或针对性追问）。 */
public record AiDiagnosisActionResponse(
        String kind, String targetKind, String targetId, String label, String prompt, String verificationStatus) {}
