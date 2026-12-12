package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;

/**
 * 单次诊断编排的最终结构化产出。
 *
 * <p>当对象不可见或无权限时 {@code snapshot} 为 {@code null}，并以统一不可用原因返回，零模型调用。
 */
public record DiagnosisOutcome(
        EvidenceSnapshot snapshot,
        List<String> matchedKnowledgeRefs,
        List<AllowedCheck> orderedChecks,
        boolean degraded,
        String degradationReason,
        boolean modelInvoked) {

    public DiagnosisOutcome {
        matchedKnowledgeRefs = matchedKnowledgeRefs == null ? List.of() : List.copyOf(matchedKnowledgeRefs);
        orderedChecks = orderedChecks == null ? List.of() : List.copyOf(orderedChecks);
    }

    public static DiagnosisOutcome unavailable(String reason) {
        return new DiagnosisOutcome(null, List.of(), List.of(), true, reason, false);
    }
}
