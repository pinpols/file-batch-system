package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.SystemPipelineCatalog;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowDagService.DagNodeResolution;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;

/**
 * 工作流启动执行快照的序列化与初始节点解析协作者。
 *
 * <p>从 {@link DefaultWorkflowRunLaunchService} 拆离 DAG 快照构造与反序列化职责，降低启动编排类复杂度。
 */
final class WorkflowLaunchSnapshotSupport {

    private WorkflowLaunchSnapshotSupport() {}

    static String serializeLaunchParams(LaunchRequest request) {
        Map<String, Object> launchParams = request.params() == null ? Map.of() : request.params();
        return JsonUtils.toJson(launchParams);
    }

    record SnapshotGraph(
            WorkflowDefinitionView definition,
            List<DagNodeResolution> initialNodes,
            List<WorkflowNodeEntity> nodes,
            List<WorkflowEdgeEntity> edges) {}

    static String buildExecutionSnapshot(
            LaunchRequest request,
            SnapshotGraph graph,
            OrchestratorConfigCacheService configCacheService,
            RerunJobDefinitionResolver rerunJobDefinitionResolver,
            Runnable onMissingJobDefinition,
            BiConsumer<WorkflowNodeEntity, JobDefinitionView> bundleValidator) {
        Map<String, Object> jobVersions = new LinkedHashMap<>();
        for (WorkflowNodeEntity node : graph.nodes()) {
            if (!WorkflowNodeType.JOB.code().equals(node.getNodeType()) || node.getRelatedJobCode() == null) {
                continue;
            }
            JobDefinitionView job =
                    configCacheService.findEnabledJobDefinition(request.tenantId(), node.getRelatedJobCode());
            if (job == null) {
                onMissingJobDefinition.run();
                throw BizException.of(ResultCode.NOT_FOUND, "error.job.definition_not_found");
            }
            job = rerunJobDefinitionResolver.resolve(request, node.getRelatedJobCode(), job);
            bundleValidator.accept(node, job);
            Map<String, Object> identity = new LinkedHashMap<>();
            identity.put("jobDefinitionId", job.id());
            identity.put("jobCode", job.jobCode());
            identity.put("jobType", job.jobType());
            identity.put("jobDefinitionVersion", job.version());
            SystemPipelineCatalog.forJobType(job.jobType()).ifPresent(pipeline -> {
                identity.put("systemPipelineCode", pipeline.code());
                identity.put("systemPipelineVersion", pipeline.semanticVersion());
            });
            identity.put("executionDefinition", job);
            jobVersions.put(node.getNodeCode(), identity);
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("schemaVersion", 2);
        snapshot.put("workflowDefinitionId", graph.definition().id());
        snapshot.put("workflowVersion", graph.definition().version());
        snapshot.put("workflowCalendarCode", graph.definition().calendarCode());
        snapshot.put("triggerRequestId", request.requestId());
        snapshot.put("replaySessionId", request.replaySessionId());
        snapshot.put("nodes", graph.nodes());
        snapshot.put("edges", graph.edges());
        snapshot.put("jobDefinitions", jobVersions);
        snapshot.put(
                "initialNodes",
                graph.initialNodes().stream()
                        .map(node -> Map.of("nodeCode", node.nodeCode(), "nodeType", node.nodeType()))
                        .toList());
        return JsonUtils.toJson(snapshot);
    }

    static List<DagNodeResolution> initialNodesFromSnapshot(String executionSnapshot) {
        Map<String, Object> snapshot =
                JsonUtils.fromJson(executionSnapshot, new TypeReference<Map<String, Object>>() {});
        Object rawInitialNodes = snapshot.get("initialNodes");
        if (!(rawInitialNodes instanceof List<?> items)) {
            return List.of();
        }
        List<DagNodeResolution> nodes = new ArrayList<>(items.size());
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> node)) {
                continue;
            }
            Object code = node.get("nodeCode");
            Object type = node.get("nodeType");
            if (code instanceof String nodeCode && type instanceof String nodeType) {
                nodes.add(new DagNodeResolution(nodeCode, nodeType));
            }
        }
        return List.copyOf(nodes);
    }
}
