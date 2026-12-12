package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.util.List;
import java.util.Objects;

/**
 * 面向推理适配器的最小脱敏外发投影（仅含请求内代号与 L0/L1/L2 受控字典字段）。
 *
 * <p>不包含真实租户名、真实对象 ID、跳转链接、原始日志、SQL 参数、附件正文或任何 {@link FactAvailability#UNAUTHORIZED} 事实。
 */
public record RedactedDiagnosisProjection(
        String schemaVersion,
        DiagnosisScenario scenario,
        String snapshotRef,
        List<ProjectedFact> facts,
        List<DiagnosisFinding> findings,
        List<AllowedCheck> allowedChecks,
        List<String> matchedKnowledgeRefs) {

    public RedactedDiagnosisProjection {
        Objects.requireNonNull(schemaVersion, "schemaVersion must not be null");
        Objects.requireNonNull(scenario, "scenario must not be null");
        Objects.requireNonNull(snapshotRef, "snapshotRef must not be null");
        facts = facts == null ? List.of() : List.copyOf(facts);
        findings = findings == null ? List.of() : List.copyOf(findings);
        allowedChecks = allowedChecks == null ? List.of() : List.copyOf(allowedChecks);
        matchedKnowledgeRefs = matchedKnowledgeRefs == null ? List.of() : List.copyOf(matchedKnowledgeRefs);
    }

    /** 外发投影中的单条脱敏事实。 */
    public record ProjectedFact(String id, String code, FactAvailability availability, String value) {
        public ProjectedFact {
            Objects.requireNonNull(id, "id must not be null");
            Objects.requireNonNull(code, "code must not be null");
            Objects.requireNonNull(availability, "availability must not be null");
        }
    }
}
