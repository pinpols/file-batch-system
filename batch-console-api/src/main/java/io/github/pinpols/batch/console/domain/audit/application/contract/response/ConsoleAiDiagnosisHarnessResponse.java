package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.ConsoleRecoveryDecisionCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.ConsoleRecoveryDecisionCatalog.RecoveryRule;

/**
 * Console AI 诊断 Harness 只读契约响应（与前端事实卡对齐）。
 *
 * <p>当对象不可见、跨租户或无权限时 {@code available=false} 且所有快照字段为空，统一降级原因不泄露对象存在性；无权限字段在出站映射时直接省略。
 */
public record ConsoleAiDiagnosisHarnessResponse(
        boolean available,
        String schemaVersion,
        String scenario,
        String snapshotRef,
        Instant collectedAt,
        Instant validUntil,
        List<FactItem> facts,
        List<FindingItem> findings,
        List<CheckItem> orderedChecks,
        List<String> matchedKnowledgeRefs,
        List<RecoveryGuidanceItem> recoveryGuidance,
        boolean degraded,
        String degradationReason,
        boolean modelInvoked) {

    public ConsoleAiDiagnosisHarnessResponse {
        facts = facts == null ? List.of() : List.copyOf(facts);
        findings = findings == null ? List.of() : List.copyOf(findings);
        orderedChecks = orderedChecks == null ? List.of() : List.copyOf(orderedChecks);
        matchedKnowledgeRefs = matchedKnowledgeRefs == null ? List.of() : List.copyOf(matchedKnowledgeRefs);
        recoveryGuidance = recoveryGuidance == null ? List.of() : List.copyOf(recoveryGuidance);
    }

    public static ConsoleAiDiagnosisHarnessResponse fromOutcome(DiagnosisOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome must not be null");
        EvidenceSnapshot snapshot = outcome.snapshot();
        if (snapshot == null) {
            return new ConsoleAiDiagnosisHarnessResponse(
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    outcome.degraded(),
                    outcome.degradationReason(),
                    outcome.modelInvoked());
        }
        List<FactItem> factItems = snapshot.facts().stream()
                .filter(fact -> fact.availability() != FactAvailability.UNAUTHORIZED)
                .map(FactItem::fromFact)
                .toList();
        List<FindingItem> findingItems =
                snapshot.findings().stream().map(FindingItem::fromFinding).toList();
        List<CheckItem> checkItems =
                outcome.orderedChecks().stream().map(CheckItem::fromCheck).toList();
        List<RecoveryGuidanceItem> guidanceItems = resolveRecoveryGuidance(snapshot, factItems, findingItems);
        return new ConsoleAiDiagnosisHarnessResponse(
                true,
                snapshot.schemaVersion(),
                snapshot.scenario().name(),
                snapshot.snapshotRef(),
                snapshot.collectedAt(),
                snapshot.validUntil(),
                factItems,
                findingItems,
                checkItems,
                outcome.matchedKnowledgeRefs(),
                guidanceItems,
                outcome.degraded(),
                outcome.degradationReason(),
                outcome.modelInvoked());
    }

    private static List<RecoveryGuidanceItem> resolveRecoveryGuidance(
            EvidenceSnapshot snapshot, List<FactItem> facts, List<FindingItem> findings) {
        List<String> signals = new ArrayList<>();
        signals.add(snapshot.scenario().name());
        for (FindingItem finding : findings) {
            signals.add(finding.code());
        }
        for (FactItem fact : facts) {
            signals.add(fact.code());
        }
        return ConsoleRecoveryDecisionCatalog.matchSignals(signals).stream()
                .map(RecoveryGuidanceItem::fromRule)
                .toList();
    }

    public record RecoveryGuidanceItem(
            String code,
            String risk,
            boolean forbidBlindRetry,
            String verifyFirst,
            String recommendedAction,
            String impactScope) {

        private static RecoveryGuidanceItem fromRule(RecoveryRule rule) {
            return new RecoveryGuidanceItem(
                    rule.code(),
                    rule.risk().name(),
                    rule.forbidBlindRetry(),
                    rule.verifyFirst(),
                    rule.recommendedAction(),
                    rule.impactScope());
        }
    }

    public record FactItem(
            String id, String code, String availability, String value, String source, Instant observedAt) {

        private static FactItem fromFact(EvidenceFact fact) {
            return new FactItem(
                    fact.id(),
                    fact.code(),
                    fact.availability().name(),
                    fact.isKnown() ? fact.value() : null,
                    fact.source(),
                    fact.observedAt());
        }
    }

    public record FindingItem(String id, String code, List<String> evidenceRefs, boolean confirmed) {

        public FindingItem {
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        }

        private static FindingItem fromFinding(EvidenceFinding finding) {
            return new FindingItem(finding.id(), finding.code(), finding.evidenceRefs(), finding.confirmed());
        }
    }

    public record CheckItem(String id, String code, List<String> requiredRefs, boolean mandatory) {

        public CheckItem {
            requiredRefs = requiredRefs == null ? List.of() : List.copyOf(requiredRefs);
        }

        private static CheckItem fromCheck(AllowedCheck check) {
            return new CheckItem(check.id(), check.code(), check.requiredRefs(), check.mandatory());
        }
    }
}
