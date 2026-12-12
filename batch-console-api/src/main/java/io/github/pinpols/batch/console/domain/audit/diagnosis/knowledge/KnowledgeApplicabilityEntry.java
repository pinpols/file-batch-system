package io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;

/**
 * 已审核领域知识条目的本地适用性元数据（对应 H02 知识库契约）。
 *
 * <p>通过 {@code requiredFindingCodes}（适用条件）与 {@code excludedFindingCodes}（误判反例排除条件）在本地确定性匹配，
 * 不补造实时事实、不扩大检查权限，也不依赖外部向量化调用。
 */
public record KnowledgeApplicabilityEntry(
        String entryId,
        String version,
        String sourceSection,
        DiagnosisScenario scenario,
        Set<String> requiredFindingCodes,
        Set<String> excludedFindingCodes,
        List<String> checkCodes) {

    public KnowledgeApplicabilityEntry {
        Objects.requireNonNull(entryId, "entryId must not be null");
        Objects.requireNonNull(version, "version must not be null");
        Objects.requireNonNull(scenario, "scenario must not be null");
        requiredFindingCodes = requiredFindingCodes == null ? Set.of() : Set.copyOf(requiredFindingCodes);
        excludedFindingCodes = excludedFindingCodes == null ? Set.of() : Set.copyOf(excludedFindingCodes);
        checkCodes = checkCodes == null ? List.of() : List.copyOf(checkCodes);
    }
}
