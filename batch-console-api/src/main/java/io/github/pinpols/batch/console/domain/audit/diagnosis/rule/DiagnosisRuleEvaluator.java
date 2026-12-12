package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import java.time.Instant;
import java.util.List;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;

/**
 * 纯 Java 确定性规则评估器：根据授权后的事实集合与显式时钟计算诊断发现与允许的只读检查项。
 *
 * <p>禁止依赖数据库、网络、模型 SDK、会话或线程上下文；相同输入与时钟必须产生完全一致的结果。
 */
public interface DiagnosisRuleEvaluator {

    RuleEvaluationOutcome evaluate(DiagnosisScenario scenario, List<EvidenceFact> facts, Instant now);

    record RuleEvaluationOutcome(List<DiagnosisFinding> findings, List<AllowedCheck> allowedChecks) {
        public RuleEvaluationOutcome {
            findings = findings == null ? List.of() : List.copyOf(findings);
            allowedChecks = allowedChecks == null ? List.of() : List.copyOf(allowedChecks);
        }
    }
}
