package io.github.pinpols.batch.console.infrastructure.workflow;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.domain.workflow.application.command.WorkflowVersionSnapshotCommand;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowDefinitionVersionMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowDefinitionVersionInsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowEdgeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowNodeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowEdgeQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowNodeQuery;
import io.github.pinpols.batch.console.domain.workflow.validation.FileArrivalChannelNodeValidation;

/**
 * 负责工作流节点、边和历史版本快照的持久化辅助操作。
 *
 * <p>节点/边是工作流定义聚合的一部分，版本快照则要求使用数据库写入后的实体序列化，避免 request DTO 与实际
 * 持久化字段出现差异。这里不负责事务，事务边界仍由应用服务的 create/update/fullUpdate 持有。
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PUBLIC)
public final class WorkflowDefinitionWriteSupport {

    private static final TypeReference<List<WorkflowNodeEntity>> NODE_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<WorkflowEdgeEntity>> EDGE_LIST_TYPE = new TypeReference<>() {};

    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowEdgeMapper edgeMapper;
    private final WorkflowDefinitionVersionMapper versionMapper;
    private final ObjectMapper objectMapper;

    public void upsertNodesAndEdges(String tenantId, Long definitionId, WorkflowDefinitionSaveRequest request) {
        upsertNodesAndEdges(tenantId, definitionId, request, Map.of());
    }

    public Map<String, String> readNodeParams(String tenantId, Long definitionId) {
        WorkflowNodeQuery query = WorkflowNodeQuery.ofDefinition(tenantId, definitionId, null);
        List<WorkflowNodeEntity> nodes = nodeMapper.selectByQuery(query);
        return nodes.stream()
                .filter(node -> node.getNodeParams() != null)
                .collect(Collectors.toMap(
                        WorkflowNodeEntity::getNodeCode, WorkflowNodeEntity::getNodeParams, (first, ignored) -> first));
    }

    public void upsertNodesAndEdges(
            String tenantId,
            Long definitionId,
            WorkflowDefinitionSaveRequest request,
            Map<String, String> existingNodeParams) {
        if (request.getNodes() != null) {
            for (WorkflowDefinitionSaveRequest.NodeItem node : request.getNodes()) {
                WorkflowNodeUpsertParam param = new WorkflowNodeUpsertParam();
                param.setTenantId(tenantId);
                param.setWorkflowDefinitionId(definitionId);
                param.setNodeCode(node.getNodeCode());
                param.setNodeName(node.getNodeName());
                param.setNodeType(node.getNodeType());
                param.setRelatedJobCode(node.getRelatedJobCode());
                param.setWorkerGroup(node.getWorkerGroup());
                param.setWindowCode(node.getWindowCode());
                param.setNodeOrder(node.getNodeOrder());
                param.setRetryPolicy(node.getRetryPolicy());
                param.setRetryMaxCount(node.getRetryMaxCount());
                param.setTimeoutSeconds(node.getTimeoutSeconds());
                String submittedNodeParams = node.getNodeParams();
                String storedNodeParams = existingNodeParams.get(node.getNodeCode());
                String resolvedNodeParams = resolveNodeParams(submittedNodeParams, storedNodeParams);
                FileArrivalChannelNodeValidation.validate(node.getNodeType(), resolvedNodeParams);
                param.setNodeParams(resolvedNodeParams);
                param.setCrossDayDependencies(node.getCrossDayDependencies());
                param.setCrossDayDependencyTimeoutSeconds(node.getCrossDayDependencyTimeoutSeconds());
                param.setEnabled(node.getEnabled());
                nodeMapper.upsertWorkflowNode(param);
            }
        }
        if (request.getEdges() != null) {
            for (WorkflowDefinitionSaveRequest.EdgeItem edge : request.getEdges()) {
                WorkflowEdgeUpsertParam param = new WorkflowEdgeUpsertParam();
                param.setTenantId(tenantId);
                param.setWorkflowDefinitionId(definitionId);
                param.setFromNodeCode(edge.getFromNodeCode());
                param.setToNodeCode(edge.getToNodeCode());
                param.setEdgeType(edge.getEdgeType());
                param.setConditionExpr(edge.getConditionExpr());
                param.setEnabled(edge.getEnabled());
                edgeMapper.upsertWorkflowEdge(param);
            }
        }
    }

    private static String resolveNodeParams(String submitted, String stored) {
        if (!EmptyValues.hasText(submitted)) {
            return submitted;
        }
        String resolved = stored == null ? submitted : SecretMasking.preserveMaskedJson(submitted, stored);
        if (SecretMasking.containsMaskedSensitiveValue(resolved)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.config.masked_secret_requires_value");
        }
        return resolved;
    }

    public void appendVersionSnapshot(WorkflowVersionSnapshotCommand command) {
        String tenantId = command.tenantId();
        Long definitionId = command.definitionId();
        String workflowCode = command.workflowCode();
        Integer version = command.version();
        WorkflowDefinitionSaveRequest body = command.body();
        Boolean scheduleEnabled = command.scheduleEnabled();
        String savedBy = command.savedBy();
        WorkflowNodeQuery nodeQuery = WorkflowNodeQuery.ofDefinition(tenantId, definitionId, null);
        List<WorkflowNodeEntity> nodes = nodeMapper.selectByQuery(nodeQuery);
        WorkflowEdgeQuery edgeQuery = WorkflowEdgeQuery.ofDefinition(tenantId, definitionId, null);
        List<WorkflowEdgeEntity> edges = edgeMapper.selectByQuery(edgeQuery);
        WorkflowDefinitionVersionInsertParam param =
                snapshotInsertParam(tenantId, definitionId, workflowCode, version, body, scheduleEnabled);
        try {
            param.setNodesJson(objectMapper.writeValueAsString(nodes));
            param.setEdgesJson(objectMapper.writeValueAsString(edges));
        } catch (JsonProcessingException exception) {
            // 主路径已持久化成功；序列化失败必须让事务回滚，避免主表和历史表分裂。
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    "error.workflow.version_snapshot.serialize_failed",
                    exception.getMessage());
        }
        param.setSavedBy(savedBy);
        // summary 暂留 null，前端尚未提交该字段。
        versionMapper.insertVersionSnapshot(param);
    }

    private WorkflowDefinitionVersionInsertParam snapshotInsertParam(
            String tenantId,
            Long definitionId,
            String workflowCode,
            Integer version,
            WorkflowDefinitionSaveRequest body,
            Boolean scheduleEnabled) {
        WorkflowDefinitionVersionInsertParam param = new WorkflowDefinitionVersionInsertParam();
        param.setTenantId(tenantId);
        param.setWorkflowDefinitionId(definitionId);
        param.setWorkflowCode(workflowCode);
        param.setVersion(version);
        param.setWorkflowName(body.getWorkflowName());
        param.setWorkflowType(body.getWorkflowType());
        param.setEnabled(body.getEnabled());
        param.setScheduleEnabled(scheduleEnabled);
        param.setScheduleType(body.getScheduleType());
        param.setScheduleExpr(body.getScheduleExpr());
        param.setTimezone(body.getTimezone());
        param.setTriggerMode(body.getTriggerMode());
        param.setCalendarCode(body.getCalendarCode());
        param.setDependsOnJobCode(body.getDependsOnJobCode());
        return param;
    }

    public List<WorkflowNodeEntity> readNodesJson(String json) {
        if (EmptyValues.isBlank(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, NODE_LIST_TYPE);
        } catch (JsonProcessingException exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    "error.workflow.version_snapshot.deserialize_failed",
                    exception.getMessage());
        }
    }

    public List<WorkflowEdgeEntity> readEdgesJson(String json) {
        if (EmptyValues.isBlank(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, EDGE_LIST_TYPE);
        } catch (JsonProcessingException exception) {
            throw BizException.of(
                    ResultCode.SYSTEM_ERROR,
                    "error.workflow.version_snapshot.deserialize_failed",
                    exception.getMessage());
        }
    }
}
