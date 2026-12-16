package io.github.pinpols.batch.console.domain.audit.view;

/** 单租户按诊断场景聚合的反馈统计行。 */
public record ConsoleAiDiagnosisFeedbackScenarioStatView(
        String scenario,
        long totalFeedback,
        long helpfulCount,
        long notHelpfulCount,
        long modelInvokedCount,
        long degradedCount) {}
