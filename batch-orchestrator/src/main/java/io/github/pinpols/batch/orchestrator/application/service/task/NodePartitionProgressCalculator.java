package io.github.pinpols.batch.orchestrator.application.service.task;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.query.NodePartitionAssignment;
import io.github.pinpols.batch.orchestrator.domain.query.PartitionStatusRef;

/** 供任务结果处理使用的纯节点级分区进度计算逻辑。 */
final class NodePartitionProgressCalculator {

    private NodePartitionProgressCalculator() {}

    static Result calculate(
            List<PartitionStatusRef> statusRefs,
            List<NodePartitionAssignment> assignments,
            String nodeCode,
            WorkflowRunEntity workflowRun) {
        if (EmptyValues.isBlank(nodeCode)) {
            return new Result(0, 0, 0, 0, 0, Set.of());
        }

        Map<Long, String> statusById = indexPartitionStatuses(statusRefs);
        Set<Long> nodePartitionIds = resolveNodePartitionIds(assignments, nodeCode, workflowRun);
        return countNodeOutcomes(nodePartitionIds, statusById);
    }

    private static Map<Long, String> indexPartitionStatuses(List<PartitionStatusRef> statusRefs) {
        Map<Long, String> statusById = new LinkedHashMap<>();
        for (PartitionStatusRef ref : statusRefs) {
            if (ref != null && ref.id() != null) {
                statusById.put(ref.id(), ref.partitionStatus());
            }
        }

        return statusById;
    }

    private static Set<Long> resolveNodePartitionIds(
            List<NodePartitionAssignment> assignments, String nodeCode, WorkflowRunEntity workflowRun) {
        Set<Long> nodePartitionIds = new LinkedHashSet<>();
        for (NodePartitionAssignment assignment : assignments) {
            if (assignment == null || assignment.jobPartitionId() == null) {
                continue;
            }
            String taskNodeCode = resolveTaskNodeCode(assignment.nodeCode(), workflowRun, nodeCode);
            if (nodeCode.equals(taskNodeCode)) {
                nodePartitionIds.add(assignment.jobPartitionId());
            }
        }

        return nodePartitionIds;
    }

    private static Result countNodeOutcomes(Set<Long> nodePartitionIds, Map<Long, String> statusById) {
        long successCount = 0L;
        long failedCount = 0L;
        long cancelledCount = 0L;
        long terminatedCount = 0L;
        for (Long partitionId : nodePartitionIds) {
            String status = statusById.get(partitionId);
            if (PartitionStatus.SUCCESS.code().equals(status)) {
                successCount++;
            } else if (PartitionStatus.FAILED.code().equals(status)) {
                failedCount++;
            } else if (PartitionStatus.CANCELLED.code().equals(status)) {
                cancelledCount++;
            } else if (PartitionStatus.TERMINATED.code().equals(status)) {
                terminatedCount++;
            }
        }
        return new Result(
                nodePartitionIds.size(), successCount, failedCount, cancelledCount, terminatedCount, nodePartitionIds);
    }

    private static String resolveTaskNodeCode(
            String payloadNodeCode, WorkflowRunEntity workflowRun, String fallbackNodeCode) {
        if (EmptyValues.isNotBlank(payloadNodeCode)) {
            return payloadNodeCode;
        }
        String currentNodeCode = workflowRun == null ? null : workflowRun.getCurrentNodeCode();
        if (EmptyValues.isNotBlank(currentNodeCode)) {
            Set<String> activeNodes = TaskOutcomeStatePolicy.parseActiveNodes(currentNodeCode);
            if (activeNodes.size() == 1) {
                return activeNodes.iterator().next();
            }
        }
        return fallbackNodeCode;
    }

    record Result(
            int partitionCount,
            long successCount,
            long failedCount,
            long cancelledCount,
            long terminatedCount,
            Set<Long> partitionIds) {

        long unsuccessfulCount() {
            return failedCount + cancelledCount + terminatedCount;
        }

        boolean allFinished() {
            return partitionCount > 0 && successCount + unsuccessfulCount() == partitionCount;
        }
    }
}
