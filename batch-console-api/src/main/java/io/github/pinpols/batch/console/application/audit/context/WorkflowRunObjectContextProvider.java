package io.github.pinpols.batch.console.application.audit.context;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver.ResolvedObjectContext;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisActionResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisEvidenceResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowExecutionProgressResponse;

/** 工作流运行（WORKFLOW_RUN）对象上下文解析策略。 */
@Component
@RequiredArgsConstructor
public class WorkflowRunObjectContextProvider implements AiObjectContextProvider {

    private final ObjectProvider<WorkflowExecutionQueryService> workflowExecutionQueryServiceProvider;

    @Override
    public String supportedObjectType() {
        return AiObjectContextSupport.OBJECT_WORKFLOW_RUN;
    }

    @Override
    public Optional<ResolvedObjectContext> resolve(String tenantId, long runId) {
        WorkflowExecutionQueryService service = workflowExecutionQueryServiceProvider.getIfAvailable();
        if (service == null) {
            return Optional.empty();
        }
        WorkflowExecutionProgressResponse progress;
        try {
            progress = service.progress(tenantId, runId);
        } catch (BizException ex) {
            return Optional.empty();
        }
        if (progress == null || !tenantId.equals(progress.tenantId())) {
            return Optional.empty();
        }
        Instant collectedAt = progress.generatedAt() != null ? progress.generatedAt() : Instant.now();
        List<WorkflowExecutionProgressResponse.NodeProgress> nodes =
                progress.nodes() == null ? List.of() : progress.nodes();
        List<WorkflowExecutionProgressResponse.Edge> edges = progress.edges() == null ? List.of() : progress.edges();

        WorkflowClassification classified = classifyWorkflow(progress, nodes);
        int impactedCount = countDownstreamNodes(classified.blockedCodes(), edges);
        List<AiDiagnosisEvidenceResponse> evidences = buildWorkflowEvidences(progress, classified, collectedAt);
        List<AiDiagnosisActionResponse> actions = buildWorkflowActions(progress, classified, impactedCount);

        String runIdText = String.valueOf(progress.workflowRunId());
        String bizDate = progress.bizDate() == null ? null : progress.bizDate().toString();
        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                classified.category(),
                AiObjectContextSupport.OBJECT_WORKFLOW_RUN,
                runIdText,
                bizDate,
                progress.runStatus(),
                classified.blockedLabels(),
                impactedCount,
                classified.reason(),
                collectedAt,
                evidences,
                actions);

        // 外发给模型的对象快照仅包含分类、计数与请求内代号，不暴露真实内部运行 ID 与业务节点名称。
        int blockedNodeCount = EmptyValues.isEmpty(classified.blockedLabels())
                ? 0
                : classified.blockedLabels().size();
        String snapshot = """
                objectType=WORKFLOW_RUN objectRef=WF_RUN_REF bizDate=%s runStatus=%s collectedAt=%s
                category=%s blockedNodeCount=%s impactedDownstreamCount=%s
                """.formatted(
                bizDate == null ? "-" : bizDate,
                progress.runStatus(),
                collectedAt,
                classified.category(),
                blockedNodeCount,
                impactedCount).stripTrailing();
        return Optional.of(new ResolvedObjectContext(snapshot, diagnosis));
    }

    private WorkflowClassification classifyWorkflow(
            WorkflowExecutionProgressResponse progress, List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        List<WorkflowExecutionProgressResponse.NodeProgress> failed = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> unconfirmed = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> waiting = new ArrayList<>();
        List<WorkflowExecutionProgressResponse.NodeProgress> pending = new ArrayList<>();
        for (WorkflowExecutionProgressResponse.NodeProgress node : nodes) {
            String status = effectiveNodeStatus(node);
            if (AiObjectContextSupport.FAILED_STATUSES.contains(status)) {
                failed.add(node);
            } else if (isResultUnconfirmed(node)) {
                unconfirmed.add(node);
            } else if (AiObjectContextSupport.WAIT_STATUSES.contains(status)) {
                waiting.add(node);
            } else if (AiObjectContextSupport.PENDING_STATUSES.contains(status)
                    || ("READY".equals(node.nodeStatus()) && node.jobInstanceId() == null)) {
                pending.add(node);
            }
        }
        if (EmptyValues.isNotEmpty(failed)) {
            WorkflowExecutionProgressResponse.NodeProgress first = failed.get(0);
            String codeSuffix = EmptyValues.hasText(first.errorCode()) ? "（错误码 " + first.errorCode() + "）" : "";
            return new WorkflowClassification(
                    "NODE_FAILED",
                    nodeCodes(failed),
                    nodeLabels(failed),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 执行失败" + codeSuffix);
        }
        if (EmptyValues.isNotEmpty(unconfirmed)) {
            WorkflowExecutionProgressResponse.NodeProgress first = unconfirmed.get(0);
            return new WorkflowClassification(
                    "RESULT_UNCONFIRMED",
                    nodeCodes(unconfirmed),
                    nodeLabels(unconfirmed),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 仍为 READY，但子作业已变为 " + first.jobInstanceStatus());
        }
        if (EmptyValues.isNotEmpty(waiting)) {
            WorkflowExecutionProgressResponse.NodeProgress first = waiting.get(0);
            return new WorkflowClassification(
                    "UPSTREAM_DEPENDENCY",
                    nodeCodes(waiting),
                    nodeLabels(waiting),
                    first.jobInstanceId(),
                    "节点 " + displayName(first) + " 正在等待上游或跨日依赖满足");
        }
        if (EmptyValues.isNotEmpty(pending)
                && !AiObjectContextSupport.SUCCESS_STATUSES.contains(progress.runStatus())) {
            int maxCount = Math.min(2, pending.size());
            List<WorkflowExecutionProgressResponse.NodeProgress> focus = pending.subList(0, maxCount);
            String firstName = displayName(focus.get(0));
            return new WorkflowClassification(
                    "NOT_STARTED",
                    nodeCodes(focus),
                    nodeLabels(focus),
                    null,
                    "节点 " + firstName + " 尚未产生执行尝试，需核查文件、依赖或队列");
        }
        if (AiObjectContextSupport.SUCCESS_STATUSES.contains(progress.runStatus())) {
            return new WorkflowClassification(
                    "COMPLETED", List.of(), List.of(), null, "工作流运行已完成（" + progress.runStatus() + "）");
        }
        return new WorkflowClassification(
                "RUNNING_NORMAL", List.of(), List.of(), null, "工作流运行正在推进中（" + progress.runStatus() + "）");
    }

    private List<AiDiagnosisEvidenceResponse> buildWorkflowEvidences(
            WorkflowExecutionProgressResponse progress, WorkflowClassification classified, Instant collectedAt) {
        List<AiDiagnosisEvidenceResponse> list = new ArrayList<>();
        String runIdText = String.valueOf(progress.workflowRunId());
        list.add(new AiDiagnosisEvidenceResponse(
                AiObjectContextSupport.OBJECT_WORKFLOW_RUN, runIdText, "工作流运行 #" + runIdText, collectedAt));

        Long primaryJobId = classified.primaryJobInstanceId();
        if (primaryJobId != null) {
            String jobIdText = String.valueOf(primaryJobId);
            list.add(new AiDiagnosisEvidenceResponse(
                    AiObjectContextSupport.OBJECT_JOB_INSTANCE, jobIdText, "关联作业实例 #" + jobIdText, collectedAt));
        }

        Long defId = progress.workflowDefinitionId();
        if (defId != null) {
            String defIdText = String.valueOf(defId);
            list.add(new AiDiagnosisEvidenceResponse("WORKFLOW_DAG", defIdText, "完整工作流 DAG", collectedAt));
        }
        return List.copyOf(list);
    }

    private List<AiDiagnosisActionResponse> buildWorkflowActions(
            WorkflowExecutionProgressResponse progress, WorkflowClassification classified, int impactedCount) {
        List<AiDiagnosisActionResponse> actions = new ArrayList<>();
        Long primaryJobId = classified.primaryJobInstanceId();
        if ("NODE_FAILED".equals(classified.category()) && primaryJobId != null) {
            String jobIdText = String.valueOf(primaryJobId);
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    AiObjectContextSupport.OBJECT_JOB_INSTANCE,
                    jobIdText,
                    "打开失败作业实例 #" + jobIdText,
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    AiObjectContextSupport.OBJECT_DEAD_LETTER,
                    null,
                    "核查关联死信/Outbox",
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        } else if ("UPSTREAM_DEPENDENCY".equals(classified.category())) {
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    "DEPENDENCY_WAIT",
                    null,
                    "核查依赖等待与调度快照",
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        } else if ("RESULT_UNCONFIRMED".equals(classified.category())) {
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE,
                    "OUTBOX",
                    null,
                    "核查 Outbox 结果回报队列",
                    null,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        } else if ("NOT_STARTED".equals(classified.category())) {
            actions.add(new AiDiagnosisActionResponse(
                    AiObjectContextSupport.ACTION_NAVIGATE, "FILES", null, "检查批次文件到达状态", null, "UNVERIFIED"));
        }
        if (EmptyValues.isNotEmpty(classified.blockedLabels())) {
            String focus = classified.blockedLabels().get(0);
            String promptText = "基于工作流运行 #"
                    + progress.workflowRunId()
                    + " 中节点「"
                    + focus
                    + "」的当前状态（影响 "
                    + impactedCount
                    + " 个下游节点），给出安全核查与恢复步骤。";
            actions.add(new AiDiagnosisActionResponse(
                    "PROMPT",
                    null,
                    null,
                    "分析「" + focus + "」影响面与恢复顺序",
                    promptText,
                    AiObjectContextSupport.STATUS_CONFIRMED));
        }
        return List.copyOf(actions);
    }

    private static int countDownstreamNodes(
            List<String> startCodes, List<WorkflowExecutionProgressResponse.Edge> edges) {
        if (EmptyValues.isEmpty(startCodes) || EmptyValues.isEmpty(edges)) {
            return 0;
        }
        Map<String, List<String>> graph = new HashMap<>();
        for (WorkflowExecutionProgressResponse.Edge edge : edges) {
            graph.computeIfAbsent(edge.fromNodeCode(), k -> new ArrayList<>()).add(edge.toNodeCode());
        }
        Set<String> visited = new HashSet<>(startCodes);
        Queue<String> queue = new ArrayDeque<>(startCodes);
        int count = 0;
        while (EmptyValues.isNotEmpty(queue)) {
            String current = queue.poll();
            for (String next : graph.getOrDefault(current, List.of())) {
                if (visited.add(next)) {
                    count++;
                    queue.add(next);
                }
            }
        }
        return count;
    }

    private static String effectiveNodeStatus(WorkflowExecutionProgressResponse.NodeProgress node) {
        if ("READY".equals(node.nodeStatus())
                && ("RUNNING".equals(node.jobInstanceStatus()) || "PAUSED".equals(node.jobInstanceStatus()))) {
            return node.jobInstanceStatus();
        }
        return node.nodeStatus() == null ? "" : node.nodeStatus();
    }

    private static boolean isResultUnconfirmed(WorkflowExecutionProgressResponse.NodeProgress node) {
        if (!"READY".equals(node.nodeStatus())) {
            return false;
        }
        return "SUCCESS".equals(node.jobInstanceStatus()) || "FAILED".equals(node.jobInstanceStatus());
    }

    private static String displayName(WorkflowExecutionProgressResponse.NodeProgress node) {
        return EmptyValues.hasText(node.nodeName()) ? node.nodeName() : node.nodeCode();
    }

    private static List<String> nodeCodes(List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        return nodes.stream()
                .map(WorkflowExecutionProgressResponse.NodeProgress::nodeCode)
                .toList();
    }

    private static List<String> nodeLabels(List<WorkflowExecutionProgressResponse.NodeProgress> nodes) {
        return nodes.stream().map(WorkflowRunObjectContextProvider::displayName).toList();
    }

    private record WorkflowClassification(
            String category,
            List<String> blockedCodes,
            List<String> blockedLabels,
            Long primaryJobInstanceId,
            String reason) {}
}
