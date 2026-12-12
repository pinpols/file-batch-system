package io.github.pinpols.batch.console.domain.audit.diagnosis.validator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisValidationResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;

/**
 * 纯 Java 诊断排序结果校验器（先校验后展示）。
 *
 * <p>校验规则：
 *
 * <ol>
 *   <li>{@code snapshotRef} 必须与当前服务端快照完全一致，拒绝跨快照结果。
 *   <li>排序结果非空、无重复 {@code checkRef}，且每个 {@code checkRef} 均属于当前快照授权的 {@link AllowedCheck}。
 *   <li>每个 {@code supportRef} 必须属于当前快照的有效事实（非 {@code UNAUTHORIZED}）或发现项。
 *   <li>每个检查项声明的 {@code requiredRefs} 前提必须同时存在于当前快照和该条目的 {@code supportRefs} 中。
 *   <li>服务端 {@code mandatory=true} 必看项始终固定保留在最前，模型不得隐藏或重排至其之前。
 * </ol>
 */
public final class DiagnosisRankingValidator {

    public static final String REJECT_EMPTY_RESULT = "EMPTY_RANKING_RESULT";
    public static final String REJECT_SNAPSHOT_MISMATCH = "SNAPSHOT_REF_MISMATCH";
    public static final String REJECT_DUPLICATE_CHECK = "DUPLICATE_CHECK_REF";
    public static final String REJECT_UNKNOWN_CHECK = "UNKNOWN_CHECK_REF";
    public static final String REJECT_UNKNOWN_SUPPORT_REF = "UNKNOWN_SUPPORT_REF";
    public static final String REJECT_MISSING_PREREQUISITE = "MISSING_CHECK_PREREQUISITE";

    public DiagnosisValidationResult validate(EvidenceSnapshot snapshot, ModelRankingResult rankingResult) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        if (rankingResult == null || EmptyValues.isEmpty(rankingResult.orderedChecks())) {
            return DiagnosisValidationResult.rejected(REJECT_EMPTY_RESULT, "model returned empty ranking");
        }
        if (!snapshot.snapshotRef().equals(rankingResult.snapshotRef())) {
            return DiagnosisValidationResult.rejected(REJECT_SNAPSHOT_MISMATCH, "model snapshotRef mismatch");
        }

        Map<String, AllowedCheck> allowedById = new LinkedHashMap<>();
        for (AllowedCheck check : snapshot.allowedChecks()) {
            allowedById.put(check.id(), check);
        }

        Set<String> validEvidenceRefs = collectValidRefs(snapshot);
        Set<String> seenCheckIds = new LinkedHashSet<>();
        List<AllowedCheck> rankedOptional = new ArrayList<>();

        for (RankedCheckItem item : rankingResult.orderedChecks()) {
            if (!seenCheckIds.add(item.checkRef())) {
                return DiagnosisValidationResult.rejected(REJECT_DUPLICATE_CHECK, "duplicate checkRef in ranking");
            }
            AllowedCheck allowed = allowedById.get(item.checkRef());
            if (allowed == null) {
                return DiagnosisValidationResult.rejected(REJECT_UNKNOWN_CHECK, "forged or unauthorized checkRef");
            }
            for (String supportRef : item.supportRefs()) {
                if (!validEvidenceRefs.contains(supportRef)) {
                    return DiagnosisValidationResult.rejected(
                            REJECT_UNKNOWN_SUPPORT_REF, "supportRef not present in current snapshot");
                }
            }
            if (!item.supportRefs().containsAll(allowed.requiredRefs())
                    || !validEvidenceRefs.containsAll(allowed.requiredRefs())) {
                return DiagnosisValidationResult.rejected(
                        REJECT_MISSING_PREREQUISITE, "checkRef missing required evidence prerequisites");
            }
            if (!allowed.mandatory()) {
                rankedOptional.add(allowed);
            }
        }

        List<AllowedCheck> merged = mergeMandatoryFirst(snapshot.allowedChecks(), rankedOptional);
        return DiagnosisValidationResult.accepted(merged);
    }

    private static Set<String> collectValidRefs(EvidenceSnapshot snapshot) {
        Set<String> refs = new LinkedHashSet<>();
        for (EvidenceFact fact : snapshot.facts()) {
            if (fact.availability() != FactAvailability.UNAUTHORIZED) {
                refs.add(fact.id());
            }
        }
        for (DiagnosisFinding finding : snapshot.findings()) {
            refs.add(finding.id());
        }
        return refs;
    }

    private static List<AllowedCheck> mergeMandatoryFirst(
            List<AllowedCheck> allAllowed, List<AllowedCheck> rankedOptional) {
        List<AllowedCheck> result = new ArrayList<>();
        for (AllowedCheck check : allAllowed) {
            if (check.mandatory()) {
                result.add(check);
            }
        }
        result.addAll(rankedOptional);
        return result;
    }
}
