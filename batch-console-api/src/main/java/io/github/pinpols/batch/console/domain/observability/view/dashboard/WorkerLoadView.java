package io.github.pinpols.batch.console.domain.observability.view.dashboard;

import java.util.List;

/** Dashboard worker 负载与槽位容量统计。 */
public record WorkerLoadView(
        List<StatusCountView> byStatus,
        List<WorkerGroupStatusCountView> byWorkerGroup,
        List<ActivePartitionView> activePartitionsByWorker,
        List<WorkerCapacityView> workerCapacities) {

    public WorkerLoadView {
        byStatus = byStatus == null ? List.of() : byStatus;
        byWorkerGroup = byWorkerGroup == null ? List.of() : byWorkerGroup;
        activePartitionsByWorker = activePartitionsByWorker == null ? List.of() : activePartitionsByWorker;
        workerCapacities = workerCapacities == null ? List.of() : workerCapacities;
    }

    public WorkerLoadView(
            List<StatusCountView> byStatus,
            List<WorkerGroupStatusCountView> byWorkerGroup,
            List<ActivePartitionView> activePartitionsByWorker) {
        this(byStatus, byWorkerGroup, activePartitionsByWorker, List.of());
    }
}
