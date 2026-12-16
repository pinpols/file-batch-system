package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * 单租户 AI 成本、诊断质量与降级治理月度聚合响应（H11 / SEC-11）。
 *
 * <p>严格限定为当前认证租户内的授权统计聚合，区分估算费用与实际供应商账单；不包含任何提示正文、技能路由细节或其他租户数据。
 */
public record ConsoleAiDiagnosisSummaryResponse(
        String month, CostOverview cost, FeedbackQualityOverview feedback, AuditDecisionOverview audit) {

    public ConsoleAiDiagnosisSummaryResponse {
        cost = cost == null ? CostOverview.empty(month) : cost;
        feedback = feedback == null ? FeedbackQualityOverview.empty() : feedback;
        audit = audit == null ? AuditDecisionOverview.empty() : audit;
    }

    /** 成本与预算概览（明确标注为平台估算口径，实际结算以供应商账单为准）。 */
    public record CostOverview(
            String month,
            long requestCount,
            long promptTokens,
            long completionTokens,
            BigDecimal estimatedCostUsd,
            BigDecimal reservedCostUsd,
            BigDecimal monthlyBudgetUsd,
            String costBasis) {
        public static final String COST_BASIS_ESTIMATED = "ESTIMATED_LOCAL_RATE";

        static CostOverview empty(String month) {
            return new CostOverview(
                    month, 0L, 0L, 0L, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, COST_BASIS_ESTIMATED);
        }
    }

    /** 诊断反馈质量与降级分布。 */
    public record FeedbackQualityOverview(
            long totalFeedback,
            long helpfulCount,
            long notHelpfulCount,
            Double helpfulRate,
            long modelInvokedCount,
            long degradedCount,
            List<ScenarioFeedbackCount> byScenario,
            List<ReasonFeedbackCount> topReasons) {
        public FeedbackQualityOverview {
            byScenario = byScenario == null ? List.of() : List.copyOf(byScenario);
            topReasons = topReasons == null ? List.of() : List.copyOf(topReasons);
        }

        static FeedbackQualityOverview empty() {
            return new FeedbackQualityOverview(0L, 0L, 0L, null, 0L, 0L, List.of(), List.of());
        }
    }

    public record ScenarioFeedbackCount(
            String scenario,
            long totalFeedback,
            long helpfulCount,
            long notHelpfulCount,
            long modelInvokedCount,
            long degradedCount) {}

    public record ReasonFeedbackCount(String reasonCode, long count) {}

    /** 单租户月度 AI 审计决策聚合（不含提示正文或技能明细）。 */
    public record AuditDecisionOverview(
            long totalEvents,
            long approvedCount,
            long rejectedCount,
            long failedCount,
            List<DecisionCount> byDecision) {
        public AuditDecisionOverview {
            byDecision = byDecision == null ? List.of() : List.copyOf(byDecision);
        }

        static AuditDecisionOverview empty() {
            return new AuditDecisionOverview(0L, 0L, 0L, 0L, List.of());
        }
    }

    public record DecisionCount(String decision, long count) {}
}
