package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import java.util.List;
import java.util.Objects;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;

/**
 * 最小外发投影构造器（纯 Java）。
 *
 * <p>负责将服务端 {@link EvidenceSnapshot} 裁剪为可交给推理适配器的 {@link RedactedDiagnosisProjection}：
 *
 * <ul>
 *   <li>直接省略 {@link FactAvailability#UNAUTHORIZED} 事实，防止通过缺失描述反推对象存在。
 *   <li>仅当 {@link FactAvailability#KNOWN} 时携带标量值；非 {@code KNOWN} 状态强制置空值，防止缺测填零。
 *   <li>剔除数据源细节与服务端时间戳，仅保留请求内证据编号、受控字典码与引用关系。
 * </ul>
 */
public final class DiagnosisProjectionBuilder {

    public RedactedDiagnosisProjection build(EvidenceSnapshot snapshot, List<String> matchedKnowledgeRefs) {
        Objects.requireNonNull(snapshot, "snapshot must not be null");
        List<RedactedDiagnosisProjection.ProjectedFact> projectedFacts = snapshot.facts().stream()
                .filter(fact -> fact.availability() != FactAvailability.UNAUTHORIZED)
                .map(DiagnosisProjectionBuilder::toProjectedFact)
                .toList();
        return new RedactedDiagnosisProjection(
                snapshot.schemaVersion(),
                snapshot.scenario(),
                snapshot.snapshotRef(),
                projectedFacts,
                snapshot.findings(),
                snapshot.allowedChecks(),
                matchedKnowledgeRefs);
    }

    private static RedactedDiagnosisProjection.ProjectedFact toProjectedFact(EvidenceFact fact) {
        String safeValue = fact.isKnown() ? fact.value() : null;
        return new RedactedDiagnosisProjection.ProjectedFact(fact.id(), fact.code(), fact.availability(), safeValue);
    }
}
