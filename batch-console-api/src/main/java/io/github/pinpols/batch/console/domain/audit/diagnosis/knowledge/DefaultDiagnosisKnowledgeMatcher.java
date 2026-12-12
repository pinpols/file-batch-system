package io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;

/**
 * 基于已审核条目清单的本地确定性知识匹配器。
 *
 * <p>命中条件：场景一致、全部 {@code requiredFindingCodes} 均存在于已确认发现中，且未命中任何 {@code excludedFindingCodes}。
 */
public final class DefaultDiagnosisKnowledgeMatcher implements DiagnosisKnowledgeMatcher {

    private final List<KnowledgeApplicabilityEntry> entries;

    public DefaultDiagnosisKnowledgeMatcher(List<KnowledgeApplicabilityEntry> entries) {
        this.entries = entries == null ? List.of() : List.copyOf(entries);
    }

    @Override
    public List<KnowledgeApplicabilityEntry> match(DiagnosisScenario scenario, List<DiagnosisFinding> findings) {
        Objects.requireNonNull(scenario, "scenario must not be null");
        Set<String> confirmedCodes = findings == null
                ? Set.of()
                : findings.stream()
                        .filter(DiagnosisFinding::confirmed)
                        .map(DiagnosisFinding::code)
                        .collect(Collectors.toSet());
        return entries.stream()
                .filter(entry -> entry.scenario() == scenario)
                .filter(entry -> !EmptyValues.isEmpty(entry.requiredFindingCodes()))
                .filter(entry -> confirmedCodes.containsAll(entry.requiredFindingCodes()))
                .filter(entry -> entry.excludedFindingCodes().stream().noneMatch(confirmedCodes::contains))
                .toList();
    }
}
