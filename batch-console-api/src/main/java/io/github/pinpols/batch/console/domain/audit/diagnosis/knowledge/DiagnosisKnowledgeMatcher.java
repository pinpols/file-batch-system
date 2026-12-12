package io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge;

import java.util.List;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;

/** 本地领域知识匹配器：按场景、已确认发现代码和反例排除条件筛选已审核知识条目。 */
public interface DiagnosisKnowledgeMatcher {

    List<KnowledgeApplicabilityEntry> match(DiagnosisScenario scenario, List<DiagnosisFinding> findings);
}
