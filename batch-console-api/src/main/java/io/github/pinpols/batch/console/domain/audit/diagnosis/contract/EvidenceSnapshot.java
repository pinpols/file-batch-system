package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 单次诊断请求在服务端冻结的证据快照。 */
public record EvidenceSnapshot(
        String schemaVersion,
        DiagnosisScenario scenario,
        String snapshotRef,
        Instant collectedAt,
        Instant validUntil,
        List<EvidenceFact> facts,
        List<DiagnosisFinding> findings,
        List<AllowedCheck> allowedChecks) {

    public static final String CURRENT_SCHEMA_VERSION = "1";

    public EvidenceSnapshot {
        Objects.requireNonNull(schemaVersion, "schemaVersion must not be null");
        Objects.requireNonNull(scenario, "scenario must not be null");
        Objects.requireNonNull(snapshotRef, "snapshotRef must not be null");
        Objects.requireNonNull(collectedAt, "collectedAt must not be null");
        facts = facts == null ? List.of() : List.copyOf(facts);
        findings = findings == null ? List.of() : List.copyOf(findings);
        allowedChecks = allowedChecks == null ? List.of() : List.copyOf(allowedChecks);
    }

    public boolean isExpiredAt(Instant now) {
        return validUntil != null && now != null && now.isAfter(validUntil);
    }
}
