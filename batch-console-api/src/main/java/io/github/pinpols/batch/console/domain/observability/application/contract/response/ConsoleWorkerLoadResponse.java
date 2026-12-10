package io.github.pinpols.batch.console.domain.observability.application.contract.response;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import io.github.pinpols.batch.console.domain.observability.view.dashboard.ActivePartitionView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.StatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerCapacityView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerGroupStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerLoadView;

/** dashboard worker-load 响应：按状态 / 按 worker 组 / 活跃分区 / 槽位容量分母与水位汇总。 */
public record ConsoleWorkerLoadResponse(
        List<StatusCountEntry> byStatus,
        List<GroupStatusCountEntry> byWorkerGroup,
        List<WorkerActivePartitionsEntry> activePartitionsByWorker,
        List<WorkerCapacityEntry> workerCapacities,
        WorkerCapacitySummary capacitySummary) {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final String UNKNOWN = "UNKNOWN";

    public record StatusCountEntry(String status, Long count) {

        static StatusCountEntry from(StatusCountView row) {
            return new StatusCountEntry(
                    row.status() == null ? UNKNOWN : row.status(), row.count() == null ? 0L : row.count());
        }
    }

    public record GroupStatusCountEntry(String workerGroup, String status, Long count) {

        static GroupStatusCountEntry from(WorkerGroupStatusCountView row) {
            return new GroupStatusCountEntry(
                    row.workerGroup() == null ? UNKNOWN : row.workerGroup(),
                    row.status() == null ? UNKNOWN : row.status(),
                    row.count() == null ? 0L : row.count());
        }
    }

    public record WorkerActivePartitionsEntry(String workerCode, Long activePartitions) {

        static WorkerActivePartitionsEntry from(ActivePartitionView row) {
            return new WorkerActivePartitionsEntry(
                    row.workerCode() == null ? UNKNOWN : row.workerCode(),
                    row.activePartitions() == null ? 0L : row.activePartitions());
        }
    }

    public record WorkerCapacityEntry(
            String workerCode,
            String workerGroup,
            String status,
            int currentLoad,
            int maxConcurrent,
            BigDecimal utilizationPercent) {

        static WorkerCapacityEntry from(WorkerCapacityView row) {
            int current = row.currentLoad() == null ? 0 : Math.max(0, row.currentLoad());
            int max = row.maxConcurrent() == null ? 0 : Math.max(0, row.maxConcurrent());
            return new WorkerCapacityEntry(
                    row.workerCode() == null ? UNKNOWN : row.workerCode(),
                    row.workerGroup() == null ? UNKNOWN : row.workerGroup(),
                    row.status() == null ? UNKNOWN : row.status(),
                    current,
                    max,
                    calculateUtilization(current, max));
        }
    }

    public record WorkerCapacitySummary(
            long totalCurrentLoad,
            long totalMaxConcurrent,
            long onlineCurrentLoad,
            long onlineMaxConcurrent,
            BigDecimal utilizationPercent) {}

    public static ConsoleWorkerLoadResponse from(WorkerLoadView view) {
        if (view == null) {
            return null;
        }
        List<WorkerCapacityEntry> capacities =
                view.workerCapacities().stream().map(WorkerCapacityEntry::from).toList();
        WorkerCapacitySummary summary = summarizeCapacities(capacities);
        return new ConsoleWorkerLoadResponse(
                view.byStatus().stream().map(StatusCountEntry::from).toList(),
                view.byWorkerGroup().stream().map(GroupStatusCountEntry::from).toList(),
                view.activePartitionsByWorker().stream()
                        .map(WorkerActivePartitionsEntry::from)
                        .toList(),
                capacities,
                summary);
    }

    private static WorkerCapacitySummary summarizeCapacities(List<WorkerCapacityEntry> capacities) {
        long totalCurrent = 0L;
        long totalMax = 0L;
        long onlineCurrent = 0L;
        long onlineMax = 0L;
        for (WorkerCapacityEntry entry : capacities) {
            totalCurrent += entry.currentLoad();
            totalMax += entry.maxConcurrent();
            if ("ONLINE".equalsIgnoreCase(entry.status())) {
                onlineCurrent += entry.currentLoad();
                onlineMax += entry.maxConcurrent();
            }
        }
        // 水位优先按在线可调度节点计算；无在线节点时退回全量分母，全 0 时返回 0.0
        long denominator = onlineMax > 0 ? onlineMax : totalMax;
        long numerator = onlineMax > 0 ? onlineCurrent : totalCurrent;
        return new WorkerCapacitySummary(
                totalCurrent, totalMax, onlineCurrent, onlineMax, calculateUtilization(numerator, denominator));
    }

    private static BigDecimal calculateUtilization(long current, long max) {
        if (max <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(current).multiply(HUNDRED).divide(BigDecimal.valueOf(max), 1, RoundingMode.HALF_UP);
    }
}
