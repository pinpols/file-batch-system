package io.github.pinpols.batch.console.domain.ops.application;

/**
 * 入口受理与消化能力联动估算器：基于当前积压量、真实在线并发槽位与业务日截止剩余分钟数， 输出「预计消化耗时 vs 业务截止时间」预警级别与反压建议。
 */
public final class IntakeDigestEstimator {

    public enum DigestRiskLevel {
        IDLE,
        SAFE,
        WARNING,
        CRITICAL
    }

    public record DigestAssessment(
            DigestRiskLevel level,
            int backlogCount,
            int estimatedDrainMinutes,
            int minutesToCutoff,
            int pressurePct,
            boolean suggestBackpressureReview) {}

    private static final int DEFAULT_AVG_JOB_MINUTES = 2;
    private static final int WARNING_PRESSURE_PCT = 70;

    private IntakeDigestEstimator() {}

    public static DigestAssessment assess(
            int backlogCount, int maxConcurrentSlots, int avgJobDurationMinutes, int minutesToCutoff) {
        int safeBacklog = Math.max(0, backlogCount);
        int safeSlots = Math.max(0, maxConcurrentSlots);
        int safeAvg = avgJobDurationMinutes > 0 ? avgJobDurationMinutes : DEFAULT_AVG_JOB_MINUTES;
        int safeCutoff = Math.max(0, minutesToCutoff);

        if (safeBacklog == 0) {
            return new DigestAssessment(DigestRiskLevel.IDLE, 0, 0, safeCutoff, 0, false);
        }

        int estimatedDrainMinutes;
        if (safeSlots == 0) {
            estimatedDrainMinutes = Math.max(safeCutoff + 1, safeBacklog * safeAvg);
        } else {
            estimatedDrainMinutes = (int) Math.ceil((double) safeBacklog / safeSlots * safeAvg);
        }

        int pressurePct = safeCutoff <= 0
                ? 999
                : Math.min(999, (int) Math.round((double) estimatedDrainMinutes / safeCutoff * 100.0));

        DigestRiskLevel level;
        if (safeSlots == 0 || estimatedDrainMinutes >= safeCutoff) {
            level = DigestRiskLevel.CRITICAL;
        } else if (pressurePct >= WARNING_PRESSURE_PCT) {
            level = DigestRiskLevel.WARNING;
        } else {
            level = DigestRiskLevel.SAFE;
        }

        return new DigestAssessment(
                level, safeBacklog, estimatedDrainMinutes, safeCutoff, pressurePct, level == DigestRiskLevel.CRITICAL);
    }
}
