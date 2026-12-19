package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.ConsoleRecoveryDecisionCatalog.RecoveryRule;

@DisplayName("确定性异常恢复决策目录（与前端共享 8 类规则）")
class ConsoleRecoveryDecisionCatalogTest {

    @Test
    @DisplayName("固化 8 类异常恢复规则且外部结果未知/待回执禁止盲目重发")
    void shouldProvideEightDeterministicRulesAndGuardExternalUnknown() {
        assertThat(ConsoleRecoveryDecisionCatalog.allRules()).hasSize(8);

        List<RecoveryRule> matched = ConsoleRecoveryDecisionCatalog.matchSignals(
                List.of("DISPATCH_SENT", "RECEIPT_PENDING", "READ_TIMEOUT"));
        assertThat(matched)
                .extracting(RecoveryRule::code)
                .containsExactlyInAnyOrder("EXTERNAL_RESULT_UNKNOWN", "DISPATCH_SENT_RECEIPT_PENDING");
        assertThat(matched).allMatch(RecoveryRule::forbidBlindRetry);
    }

    @Test
    @DisplayName("按风险优先级排序，高危规则置顶")
    void shouldSortMatchedRulesByRiskPriority() {
        List<RecoveryRule> matched =
                ConsoleRecoveryDecisionCatalog.matchSignals(List.of("PARTITION_FAILED", "BATCH_DAY_CLOSED"));
        assertThat(matched)
                .extracting(RecoveryRule::code)
                .containsExactly("BATCH_DAY_CLOSED_OR_CUTOFF", "PARTITION_PARTIAL_FAILURE");
    }
}
