package io.github.pinpols.batch.console.domain.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisValidationResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.DefaultDiagnosisKnowledgeMatcher;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.KnowledgeApplicabilityEntry;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;

@DisplayName("纯 Java 诊断内核骨架测试: 投影脱敏、知识正反例匹配与排序引用校验")
class DiagnosisKernelSkeletonTest {

    private static final Instant COLLECTED_AT = Instant.parse("2026-12-12T10:00:00Z");
    private static final Instant VALID_UNTIL = Instant.parse("2026-12-12T10:05:00Z");

    @Test
    @DisplayName("外发投影省略 UNAUTHORIZED 事实, 保留 KNOWN 零值并置空非 KNOWN 值")
    void shouldOmitUnauthorizedFactsAndPreserveKnownZero_whenBuildingProjection() {
        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_STUCK,
                "S1",
                COLLECTED_AT,
                VALID_UNTIL,
                List.of(
                        new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker_registry",
                                COLLECTED_AT,
                                COLLECTED_AT,
                                VALID_UNTIL),
                        new EvidenceFact(
                                "E2",
                                "SHARED_FALLBACK",
                                FactAvailability.NOT_COLLECTED,
                                "0",
                                "worker_registry",
                                null,
                                COLLECTED_AT,
                                VALID_UNTIL),
                        new EvidenceFact(
                                "E3",
                                "ADMIN_ONLY_METRIC",
                                FactAvailability.UNAUTHORIZED,
                                "secret",
                                "admin_diag",
                                COLLECTED_AT,
                                COLLECTED_AT,
                                VALID_UNTIL)),
                List.of(new DiagnosisFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true)),
                List.of(new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("F1", "E1"), false)));

        RedactedDiagnosisProjection projection = new DiagnosisProjectionBuilder().build(snapshot, List.of("KB-07-01"));

        assertThat(projection.facts())
                .extracting(
                        RedactedDiagnosisProjection.ProjectedFact::id,
                        RedactedDiagnosisProjection.ProjectedFact::availability,
                        RedactedDiagnosisProjection.ProjectedFact::value)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("E1", FactAvailability.KNOWN, "0"),
                        org.assertj.core.groups.Tuple.tuple("E2", FactAvailability.NOT_COLLECTED, null));
        assertThat(projection.matchedKnowledgeRefs()).containsExactly("KB-07-01");
    }

    @Test
    @DisplayName("本地知识匹配器命中适用条件, 命中反例排除条件时自动排除")
    void shouldMatchApplicableKnowledgeAndExcludeAntiExample_whenMatchingFindings() {
        KnowledgeApplicabilityEntry noWorkerEntry = new KnowledgeApplicabilityEntry(
                "KB-07-NO-WORKER",
                "v1",
                "07-cluster-stuck.md#worker-group",
                DiagnosisScenario.JOB_STUCK,
                Set.of("NO_ONLINE_WORKER_FOR_GROUP"),
                Set.of("SHARED_POOL_FALLBACK_AVAILABLE"),
                List.of("CHECK_ELIGIBLE_ROUTES"));
        DefaultDiagnosisKnowledgeMatcher matcher = new DefaultDiagnosisKnowledgeMatcher(List.of(noWorkerEntry));

        List<KnowledgeApplicabilityEntry> withoutSharedPool = matcher.match(
                DiagnosisScenario.JOB_STUCK,
                List.of(new DiagnosisFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true)));
        assertThat(withoutSharedPool)
                .extracting(KnowledgeApplicabilityEntry::entryId)
                .containsExactly("KB-07-NO-WORKER");

        List<KnowledgeApplicabilityEntry> withSharedPool = matcher.match(
                DiagnosisScenario.JOB_STUCK,
                List.of(
                        new DiagnosisFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true),
                        new DiagnosisFinding("F2", "SHARED_POOL_FALLBACK_AVAILABLE", List.of("E3"), true)));
        assertThat(withSharedPool).isEmpty();
    }

    @Test
    @DisplayName("排序校验器接受合法引用并将必看项固定置顶, 拒绝跨快照/伪造引用/缺失前提")
    void shouldValidateRankingReferencesAndRejectForgedOutputs() {
        AllowedCheck mandatory = new AllowedCheck("C0", "VERIFY_CURRENT_ATTEMPT", List.of("E1"), true);
        AllowedCheck optional1 = new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("F1", "E2"), false);
        AllowedCheck optional2 = new AllowedCheck("C2", "CHECK_OUTBOX_BACKLOG", List.of("E2"), false);
        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_STUCK,
                "S1",
                COLLECTED_AT,
                VALID_UNTIL,
                List.of(
                        new EvidenceFact(
                                "E1",
                                "GROUP_ONLINE",
                                FactAvailability.KNOWN,
                                "0",
                                "worker",
                                COLLECTED_AT,
                                COLLECTED_AT,
                                VALID_UNTIL),
                        new EvidenceFact(
                                "E2",
                                "READY_TASKS",
                                FactAvailability.KNOWN,
                                "4",
                                "task",
                                COLLECTED_AT,
                                COLLECTED_AT,
                                VALID_UNTIL)),
                List.of(new DiagnosisFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true)),
                List.of(mandatory, optional1, optional2));

        DiagnosisRankingValidator validator = new DiagnosisRankingValidator();

        DiagnosisValidationResult accepted = validator.validate(
                snapshot,
                new ModelRankingResult(
                        "S1",
                        List.of(
                                new RankedCheckItem("C2", List.of("E2")),
                                new RankedCheckItem("C1", List.of("F1", "E2")))));
        assertThat(accepted.valid()).isTrue();
        assertThat(accepted.acceptedChecks()).extracting(AllowedCheck::id).containsExactly("C0", "C2", "C1");

        DiagnosisValidationResult wrongSnapshot = validator.validate(
                snapshot, new ModelRankingResult("S2", List.of(new RankedCheckItem("C1", List.of("F1", "E2")))));
        assertThat(wrongSnapshot.valid()).isFalse();
        assertThat(wrongSnapshot.rejectionCode()).isEqualTo(DiagnosisRankingValidator.REJECT_SNAPSHOT_MISMATCH);

        DiagnosisValidationResult forgedCheck = validator.validate(
                snapshot, new ModelRankingResult("S1", List.of(new RankedCheckItem("C99", List.of("E1")))));
        assertThat(forgedCheck.valid()).isFalse();
        assertThat(forgedCheck.rejectionCode()).isEqualTo(DiagnosisRankingValidator.REJECT_UNKNOWN_CHECK);

        DiagnosisValidationResult missingPrerequisite = validator.validate(
                snapshot, new ModelRankingResult("S1", List.of(new RankedCheckItem("C1", List.of("E2")))));
        assertThat(missingPrerequisite.valid()).isFalse();
        assertThat(missingPrerequisite.rejectionCode())
                .isEqualTo(DiagnosisRankingValidator.REJECT_MISSING_PREREQUISITE);
    }
}
