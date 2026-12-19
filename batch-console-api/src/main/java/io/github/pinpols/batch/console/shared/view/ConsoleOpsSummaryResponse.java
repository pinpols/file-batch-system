package io.github.pinpols.batch.console.shared.view;

import java.time.LocalDate;

import lombok.Builder;

@Builder
public record ConsoleOpsSummaryResponse(
        String tenantId,
        long pendingApprovals,
        long openAlerts,
        long criticalAlerts,
        long runningJobs,
        long failedJobs,
        long slaBreaches,
        long onlineWorkers,
        long drainingWorkers,
        long offlineWorkers,
        long outboxRetryBacklog,
        long outboxDeliveryFailures,
        long notStartedJobs,
        long waitingJobs,
        long sentPendingReceiptCount,
        LocalDate activeBizDate,
        long bizDateTotalJobs,
        long uninstantiatedPlannedJobs,
        long openBatchDayCount,
        long succeededPendingEffective,
        long completedEffective,
        IntakeDigestSummary intakeDigest) {

    public record IntakeDigestSummary(
            String level,
            int backlogCount,
            int estimatedDrainMinutes,
            int minutesToCutoff,
            int pressurePct,
            boolean suggestBackpressureReview,
            int avgJobMinutes,
            boolean usedDefaultAvgDuration,
            boolean usedDefaultCutoff,
            int onlineMaxConcurrentSlots) {}
}
