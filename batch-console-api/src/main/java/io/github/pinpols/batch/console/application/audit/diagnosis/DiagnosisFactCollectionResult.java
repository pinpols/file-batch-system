package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;

/** 单次场景取数的原始授权事实集合与一致性标记。 */
public record DiagnosisFactCollectionResult(
        String snapshotRef,
        Instant collectedAt,
        Instant validUntil,
        List<EvidenceFact> facts,
        boolean attemptConflict) {

    public DiagnosisFactCollectionResult {
        Objects.requireNonNull(snapshotRef, "snapshotRef must not be null");
        Objects.requireNonNull(collectedAt, "collectedAt must not be null");
        facts = facts == null ? List.of() : List.copyOf(facts);
    }
}
