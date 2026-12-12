package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.util.Set;

/**
 * 诊断授权裁决结果。
 *
 * <p>跨租户、对象不存在与缺少业务读权限必须返回统一不可用语义，不泄露对象存在性。
 */
public record DiagnosisAuthorizationDecision(boolean allowed, String denialCode, Set<String> allowedFieldScopes) {

    public static final String DENY_UNAVAILABLE = "DIAGNOSIS_TARGET_UNAVAILABLE";

    public DiagnosisAuthorizationDecision {
        allowedFieldScopes = allowedFieldScopes == null ? Set.of() : Set.copyOf(allowedFieldScopes);
    }

    public static DiagnosisAuthorizationDecision allow(Set<String> allowedFieldScopes) {
        return new DiagnosisAuthorizationDecision(true, null, allowedFieldScopes);
    }

    public static DiagnosisAuthorizationDecision deny() {
        return new DiagnosisAuthorizationDecision(false, DENY_UNAVAILABLE, Set.of());
    }
}
