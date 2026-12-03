package io.github.pinpols.batch.orchestrator.application.service.task;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.WorkflowNodeCode;
import io.github.pinpols.batch.common.enums.WorkflowNodeRunStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.workflow.OrchestratorWorkflowMappers;
import io.github.pinpols.batch.orchestrator.domain.command.TaskOutcomeCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.JobInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobTaskEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateInstanceProgressParam;
import io.github.pinpols.batch.orchestrator.domain.query.JobPartitionQuery;
import io.github.pinpols.batch.orchestrator.domain.query.JobTaskQuery;
import io.github.pinpols.batch.orchestrator.domain.query.NodePartitionAssignment;
import io.github.pinpols.batch.orchestrator.domain.query.PartitionStatusRef;
import io.github.pinpols.batch.orchestrator.domain.statemachine.LifecycleEventMapper;
import io.github.pinpols.batch.orchestrator.domain.view.PartitionStatusSummary;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.github.pinpols.batch.orchestrator.service.failure.FailureClassifier;

/**
 * 负责 worker 回报后的分区、实例和 workflow 聚合推进。
 *
 * <p>task 终态写入以后，分区状态、实例进度、节点切换、父任务回报和 workflow 终态必须按固定顺序
 * 在同一 report 事务中完成。将这段聚合编排从入口服务下沉后，入口只保留 report 的身份校验、task
 * CAS 和 step 镜像更新；本类仍不声明独立事务，避免把一次回报拆成多个提交单元。调用方必须在取得
 * instance advisory lock 后加载并传入权威实例快照，本类不再重复读取同一实例。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public final class TaskOutcomeInstanceProgressor implements TimedOutWorkflowNodeProgression {

    private final OrchestratorJobMappers jobMappers;
    private final OrchestratorWorkflowMappers workflowMappers;
    private final LifecycleEventMapper<Object> lifecycleEventMapper;
    private final FailureClassifier failureClassifier;
    private final TaskOutcomeTerminalFinalizer terminalFinalizer;
    private final TaskOutcomeDagProgressor dagProgressor;
    private final TaskOutcomeWorkflowFinalizer workflowFinalizer;

    void advance(TaskOutcomeCommand command, JobTaskEntity task, JobInstanceEntity jobInstance, Instant finishedAt) {
        WorkflowRunEntity workflowRun =
                workflowMappers.workflowRunMapper.selectByNodeJobInstanceId(command.tenantId(), jobInstance.getId());
        boolean dagInstance = workflowRun != null;
        List<PartitionStatusRef> statusRefs = dagInstance
                ? jobMappers.jobPartitionMapper.selectStatusRefsByInstance(command.tenantId(), task.getJobInstanceId())
                : List.of();
        PartitionOutcomeCounts counts = dagInstance
                ? PartitionOutcomeCounts.fromStatusRefs(statusRefs)
                : PartitionOutcomeCounts.fromInstanceCounters(jobInstance);
        boolean allPartitionsFinished = counts.allFinished();
        if (!dagInstance && allPartitionsFinished) {
            verifyTerminalPartitions(command, task, counts);
        }
        WorkflowNodeProgress node = loadWorkflowNodeProgress(command, task, workflowRun, statusRefs);
        if (node.result().allFinished() && workflowRun != null) {
            List<JobPartitionEntity> partitions = loadPartitions(command, task);
            advanceCompletedWorkflowNode(command, task, jobInstance, node, partitions, finishedAt);
        }

        boolean dagContinues = workflowRun != null && EmptyValues.isNotEmpty(node.activeNodes());
        // 兄弟和后继节点可以保持 WorkflowRun 活跃，已完成的 JobInstance 仍须及时释放准入名额。
        Instant completedAt = allPartitionsFinished ? finishedAt : null;
        InstanceCompletion completion = resolveInstanceCompletion(command, jobInstance, counts, allPartitionsFinished);
        persistInstanceProgress(command, jobInstance, counts, completion, completedAt);
        finalizeJobIfTerminal(command, task, jobInstance, completion, completedAt);
        if (workflowRun != null) {
            finalizeWorkflowProgress(
                    command, node, counts.broadFailed(), allPartitionsFinished, dagContinues, finishedAt);
        }
    }

    private void verifyTerminalPartitions(
            TaskOutcomeCommand command, JobTaskEntity task, PartitionOutcomeCounts counts) {
        PartitionStatusSummary terminalVerification = jobMappers.jobPartitionMapper.selectStatusSummaryByInstance(
                command.tenantId(), task.getJobInstanceId());
        if (!counts.matches(terminalVerification)) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_progress_conflict");
        }
    }

    private WorkflowNodeProgress loadWorkflowNodeProgress(
            TaskOutcomeCommand command,
            JobTaskEntity task,
            WorkflowRunEntity workflowRun,
            List<PartitionStatusRef> statusRefs) {
        boolean dagInstance = workflowRun != null;
        String currentNodeCode = resolveCurrentNodeCode(task, workflowRun);
        List<NodePartitionAssignment> nodeAssignments = dagInstance
                ? jobMappers.jobTaskMapper.selectNodeAssignmentsByInstance(command.tenantId(), task.getJobInstanceId())
                : List.of();
        NodePartitionProgressCalculator.Result nodeProgress =
                NodePartitionProgressCalculator.calculate(statusRefs, nodeAssignments, currentNodeCode, workflowRun);
        Set<String> activeNodes = workflowRun == null
                ? new LinkedHashSet<>()
                : TaskOutcomeStatePolicy.parseActiveNodes(workflowRun.getCurrentNodeCode());
        return new WorkflowNodeProgress(workflowRun, currentNodeCode, nodeProgress, activeNodes);
    }

    private void advanceCompletedWorkflowNode(
            TaskOutcomeCommand command,
            JobTaskEntity task,
            JobInstanceEntity jobInstance,
            WorkflowNodeProgress node,
            List<JobPartitionEntity> nodeCompletionPartitions,
            Instant finishedAt) {
        List<JobPartitionEntity> successfulNodePartitions = TaskOutcomeSummaryBuilder.filterPartitionsByIds(
                nodeCompletionPartitions, node.result().partitionIds());
        Map<String, Object> nodeOutputs =
                TaskOutcomeSummaryBuilder.aggregateSuccessfulPartitionOutputs(successfulNodePartitions, command);
        TaskOutcomeDagProgressor.Context advanceContext = TaskOutcomeDagProgressor.Context.builder()
                .command(command)
                .task(task)
                .jobInstance(jobInstance)
                .workflowRun(node.workflowRun())
                .currentNodeCode(node.nodeCode())
                .nodeProgress(node.result())
                .nodeOutputs(nodeOutputs)
                .activeNodes(node.activeNodes())
                .finishedAt(finishedAt)
                .build();
        dagProgressor.advance(advanceContext);
        // 派发期游标可能残留已完成的 FORK；以最新 node_run 重建活跃集合，避免 END 成功后实例永久 RUNNING。
        refreshActiveNodes(node);
    }

    private void refreshActiveNodes(WorkflowNodeProgress node) {
        Set<String> activeNodes = node.activeNodes();
        activeNodes.clear();
        List<WorkflowNodeRunEntity> nodeRuns = workflowMappers.workflowNodeRunMapper.selectByWorkflowRunId(
                node.workflowRun().getId());
        Set<String> resolvedActiveNodes = TaskOutcomeStatePolicy.resolveActiveNodeCodes(nodeRuns);
        activeNodes.addAll(resolvedActiveNodes);
    }

    private InstanceCompletion resolveInstanceCompletion(
            TaskOutcomeCommand command,
            JobInstanceEntity jobInstance,
            PartitionOutcomeCounts counts,
            boolean allPartitionsFinished) {
        String instanceEvent = TaskOutcomeStatePolicy.resolveInstanceEvent(
                counts.success(),
                counts.failed(),
                counts.cancelled(),
                counts.terminated(),
                allPartitionsFinished,
                TaskOutcomeStatePolicy.isDryRun(jobInstance));
        String mappedStatus =
                lifecycleEventMapper.map(jobInstance, instanceEvent).toState();
        String instanceStatus =
                TaskOutcomeStatePolicy.preserveManualPause(jobInstance.getInstanceStatus(), mappedStatus);
        if (TaskOutcomeStatePolicy.shouldPromoteTerminalFailure(
                jobInstance.getInstanceStatus(),
                instanceEvent,
                counts.success(),
                counts.failed(),
                allPartitionsFinished)) {
            // 重试/补偿已完成全部分区时，旧失败终态只允许在实时统计证明全成功后收敛。
            instanceStatus = instanceEvent;
            String tenantIdForLog = LogSanitizer.value(command.tenantId());
            Long jobInstanceIdForLog = jobInstance.getId();
            String previousStatusForLog = LogSanitizer.value(jobInstance.getInstanceStatus());
            log.info(
                    "promoting stale failed job instance to success after all partitions completed:"
                            + " tenantId={} jobInstanceId={} previousStatus={} successPartitions={}",
                    tenantIdForLog,
                    jobInstanceIdForLog,
                    previousStatusForLog,
                    counts.success());
        }
        String instanceFailureClass = TaskOutcomeStatePolicy.isTerminalJobInstanceStatus(instanceStatus)
                        && (JobInstanceStatus.FAILED.code().equals(instanceStatus)
                                || JobInstanceStatus.PARTIAL_FAILED.code().equals(instanceStatus))
                ? failureClassifier.classify(command.failureClass(), null).code()
                : null;
        return new InstanceCompletion(instanceStatus, instanceFailureClass);
    }

    private void persistInstanceProgress(
            TaskOutcomeCommand command,
            JobInstanceEntity jobInstance,
            PartitionOutcomeCounts counts,
            InstanceCompletion completion,
            Instant finishedAt) {
        JobInstanceMapper progressMapper = jobMappers.jobInstanceMapper;
        UpdateInstanceProgressParam.UpdateInstanceProgressParamBuilder progressBuilder =
                UpdateInstanceProgressParam.builder()
                        .tenantId(command.tenantId())
                        .id(jobInstance.getId())
                        .instanceStatus(completion.status())
                        .successPartitionCount((int) counts.success())
                        .failedPartitionCount((int) counts.failed())
                        .cancelledPartitionCount((int) counts.cancelled())
                        .terminatedPartitionCount((int) counts.terminated());
        String resultSummary = TaskOutcomeSummaryBuilder.buildJobInstanceResultSummary(
                jobInstance, counts.success(), counts.broadFailed(), command);
        UpdateInstanceProgressParam progress = progressBuilder
                .resultSummary(resultSummary)
                .finishedAt(finishedAt)
                .failureClass(completion.failureClass())
                .expectedVersion(jobInstance.getVersion())
                .build();
        int progressUpdated = progressMapper.updateProgress(progress);
        if (progressUpdated <= 0) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_progress_conflict");
        }
        Long currentVersion = Objects.requireNonNullElse(jobInstance.getVersion(), 0L);
        Long nextVersion = currentVersion + 1;
        jobInstance.setVersion(nextVersion);
        jobInstance.setInstanceStatus(completion.status());
    }

    private void finalizeJobIfTerminal(
            TaskOutcomeCommand command,
            JobTaskEntity task,
            JobInstanceEntity jobInstance,
            InstanceCompletion completion,
            Instant completedAt) {
        if (TaskOutcomeStatePolicy.isTerminalJobInstanceStatus(completion.status())) {
            terminalFinalizer.finalizeTerminal(
                    jobInstance,
                    command,
                    completion.status(),
                    completedAt,
                    completion.failureClass(),
                    loadPartitions(command, task));
        }
    }

    private void finalizeWorkflowProgress(
            TaskOutcomeCommand command,
            WorkflowNodeProgress node,
            long failedPartitionCount,
            boolean allPartitionsFinished,
            boolean dagContinues,
            Instant finishedAt) {
        TaskOutcomeWorkflowFinalizer.Context context = TaskOutcomeWorkflowFinalizer.Context.builder()
                .command(command)
                .workflowRun(node.workflowRun())
                .failedPartitionCount(failedPartitionCount)
                .allPartitionsFinished(allPartitionsFinished)
                .dagContinues(dagContinues)
                .jobFullyComplete(allPartitionsFinished)
                .activeNodes(node.activeNodes())
                .currentNodeCode(node.nodeCode())
                .finishedAt(finishedAt)
                .build();
        workflowFinalizer.finalizeWorkflow(context);
    }

    private record WorkflowNodeProgress(
            WorkflowRunEntity workflowRun,
            String nodeCode,
            NodePartitionProgressCalculator.Result result,
            Set<String> activeNodes) {}

    private record InstanceCompletion(String status, String failureClass) {}

    /**
     * 硬超时路径已将所有活动子任务和分区置为终态后，重新协调 Workflow 节点。
     * 不同于 Worker REPORT，此处不得再次改写
     * JobInstance；只复用标准 DAG 失败传播和 Workflow 收尾逻辑。
     * 终态收敛规则。
     */
    @Override
    public void advanceTimedOutWorkflowNode(String tenantId, Long jobInstanceId, Instant finishedAt) {
        JobInstanceEntity jobInstance = jobMappers.jobInstanceMapper.selectById(tenantId, jobInstanceId);
        if (jobInstance == null) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_progress_conflict");
        }
        WorkflowRunEntity workflowRun =
                workflowMappers.workflowRunMapper.selectByNodeJobInstanceId(tenantId, jobInstanceId);
        if (workflowRun == null) {
            return;
        }
        WorkflowNodeRunEntity linkedNode = selectLatestLinkedNode(workflowRun, jobInstanceId);
        boolean linkedNodeIsMissingOrTerminal = linkedNode == null
                || WorkflowNodeRunStatus.FAILED.code().equals(linkedNode.getNodeStatus())
                || WorkflowNodeRunStatus.SUCCESS.code().equals(linkedNode.getNodeStatus())
                || WorkflowNodeRunStatus.SKIPPED.code().equals(linkedNode.getNodeStatus());
        if (linkedNodeIsMissingOrTerminal) {
            return;
        }
        JobTaskEntity task = findLinkedNodeTask(tenantId, jobInstanceId, linkedNode);
        TaskOutcomeCommand command = timedOutNodeOutcome(tenantId, task);
        WorkflowNodeProgress node = loadTimedOutNodeProgress(tenantId, jobInstanceId, workflowRun, linkedNode);
        JobPartitionQuery instancePartitionQuery = JobPartitionQuery.ofJobInstance(tenantId, jobInstanceId);
        List<JobPartitionEntity> partitions = jobMappers.jobPartitionMapper.selectByQuery(instancePartitionQuery);
        advanceCompletedWorkflowNode(command, task, jobInstance, node, partitions, finishedAt);
        long unsuccessfulCount = node.result().unsuccessfulCount();
        boolean dagContinues = !EmptyValues.isEmpty(Objects.requireNonNull(node.activeNodes()));
        finalizeWorkflowProgress(command, node, unsuccessfulCount, true, dagContinues, finishedAt);
    }

    private WorkflowNodeRunEntity selectLatestLinkedNode(WorkflowRunEntity workflowRun, Long jobInstanceId) {
        return workflowMappers.workflowNodeRunMapper.selectByWorkflowRunId(workflowRun.getId()).stream()
                .filter(node -> jobInstanceId.equals(node.getJobInstanceId()))
                .max(Comparator.comparing(node -> Objects.requireNonNullElse(node.getRunSeq(), 0)))
                .orElse(null);
    }

    private JobTaskEntity findLinkedNodeTask(String tenantId, Long jobInstanceId, WorkflowNodeRunEntity linkedNode) {
        JobTaskQuery instanceTaskQuery = JobTaskQuery.ofJobInstance(tenantId, jobInstanceId);
        List<JobTaskEntity> instanceTasks = jobMappers.jobTaskMapper.selectByQuery(instanceTaskQuery);
        return instanceTasks.stream()
                .filter(candidate -> {
                    String linkedNodeCode = linkedNode.getNodeCode();
                    String candidateNodeCode = TaskOutcomePayloadSupport.payloadStringValue(
                            candidate.getTaskPayload(), "workflowNodeCode");
                    return linkedNodeCode.equals(candidateNodeCode);
                })
                .findFirst()
                .orElseThrow(() -> BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_progress_conflict"));
    }

    private TaskOutcomeCommand timedOutNodeOutcome(String tenantId, JobTaskEntity task) {
        TaskOutcomeCommand command = TaskOutcomeCommand.builder()
                .tenantId(tenantId)
                .taskId(task.getId())
                .success(false)
                .errorCode("JOB_INSTANCE_TIMEOUT")
                .errorMessage("Job instance exceeded its configured timeout")
                .build();
        return command;
    }

    private WorkflowNodeProgress loadTimedOutNodeProgress(
            String tenantId, Long jobInstanceId, WorkflowRunEntity workflowRun, WorkflowNodeRunEntity linkedNode) {
        List<PartitionStatusRef> statusRefs =
                jobMappers.jobPartitionMapper.selectStatusRefsByInstance(tenantId, jobInstanceId);
        List<NodePartitionAssignment> nodeAssignments =
                jobMappers.jobTaskMapper.selectNodeAssignmentsByInstance(tenantId, jobInstanceId);
        NodePartitionProgressCalculator.Result nodeProgress = NodePartitionProgressCalculator.calculate(
                statusRefs, nodeAssignments, linkedNode.getNodeCode(), workflowRun);
        if (!nodeProgress.allFinished()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_progress_conflict");
        }
        Set<String> activeNodes = TaskOutcomeStatePolicy.parseActiveNodes(workflowRun.getCurrentNodeCode());
        return new WorkflowNodeProgress(workflowRun, linkedNode.getNodeCode(), nodeProgress, activeNodes);
    }

    private String resolveCurrentNodeCode(JobTaskEntity task, WorkflowRunEntity workflowRun) {
        String nodeCode = TaskOutcomePayloadSupport.payloadStringValue(
                task == null ? null : task.getTaskPayload(), "workflowNodeCode");
        if (EmptyValues.isNotBlank(nodeCode)) {
            return nodeCode;
        }
        Set<String> activeNodes = workflowRun == null
                ? Set.of()
                : TaskOutcomeStatePolicy.parseActiveNodes(workflowRun.getCurrentNodeCode());
        if (workflowRun != null && activeNodes.size() > 1) {
            throw BizException.of(
                    ResultCode.STATE_CONFLICT,
                    "error.workflow.task_payload_missing_node_code",
                    String.valueOf(task == null ? null : task.getId()));
        }
        if (EmptyValues.isNotEmpty(activeNodes)) {
            return activeNodes.iterator().next();
        }
        return WorkflowNodeCode.START.code();
    }

    private List<JobPartitionEntity> loadPartitions(TaskOutcomeCommand command, JobTaskEntity task) {
        JobPartitionQuery query = JobPartitionQuery.ofJobInstance(command.tenantId(), task.getJobInstanceId());
        return jobMappers.jobPartitionMapper.selectByQuery(query);
    }
}
