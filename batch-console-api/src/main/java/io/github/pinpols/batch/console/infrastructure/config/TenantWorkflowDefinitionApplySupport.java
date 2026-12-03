package io.github.pinpols.batch.console.infrastructure.config;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.WorkflowDefinitionSpec;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;
import io.github.pinpols.batch.console.domain.workflow.application.command.WorkflowVersionSnapshotCommand;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowDefinitionUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowDefinitionVersionUpdateParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowEdgeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.param.WorkflowNodeUpsertParam;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowNodeQuery;
import io.github.pinpols.batch.console.domain.workflow.validation.FileArrivalChannelNodeValidation;
import io.github.pinpols.batch.console.infrastructure.workflow.WorkflowDefinitionDagInspector;
import io.github.pinpols.batch.console.infrastructure.workflow.WorkflowDefinitionWriteSupport;

/**
 * 配置初始化中的 Workflow 定义、完整图及版本快照写入。
 *
 * <p>所有读写沿用调用方逐项事务；图替换失败或版本 CAS 失败时仍整体回滚该条目。
 */
@Component
@RequiredArgsConstructor
final class TenantWorkflowDefinitionApplySupport {

    private final TenantDefinitionConfigMappers definitionMappers;
    private final WorkflowDefinitionWriteSupport workflowWriteSupport;
    private final WorkflowDefinitionDagInspector workflowDagInspector;

    private WorkflowDefinitionSaveRequest buildWorkflowVersionSnapshot(
            String tenantId, WorkflowDefinitionSpec spec, WorkflowDefinitionUpsertParam param, String scheduleType) {
        WorkflowDefinitionSaveRequest snapshot = new WorkflowDefinitionSaveRequest();
        snapshot.setTenantId(tenantId);
        snapshot.setWorkflowCode(spec.getWorkflowCode());
        snapshot.setWorkflowName(spec.getWorkflowName());
        snapshot.setWorkflowType(Nullables.coalesce(spec.getWorkflowType(), "DAG"));
        snapshot.setEnabled(Nullables.coalesce(spec.getEnabled(), true));
        snapshot.setScheduleType(scheduleType);
        snapshot.setScheduleExpr(spec.getScheduleExpr());
        snapshot.setTimezone(param.getTimezone());
        snapshot.setTriggerMode(param.getTriggerMode());
        snapshot.setCalendarCode(spec.getCalendarCode());
        snapshot.setDependsOnJobCode(spec.getDependsOnJobCode());
        return snapshot;
    }

    WorkflowDefinitionEntity findWorkflowForImport(String tenantId, WorkflowDefinitionSpec spec) {
        if (EmptyValues.hasText(spec.getSingleJobCode())) {
            JobDefinitionView job = definitionMappers.jobDefinition.selectByUniqueKey(
                    tenantId, spec.getSingleJobCode().trim());
            if (job != null) {
                WorkflowDefinitionEntity managed =
                        definitionMappers.workflowDefinition.selectBySingleJobDefinitionId(tenantId, job.getId());
                if (managed != null) {
                    return managed;
                }
            }
        }
        return definitionMappers.workflowDefinition.selectLatestByCode(tenantId, spec.getWorkflowCode());
    }

    void upsertWorkflowDefinition(String tenantId, Long existingId, WorkflowDefinitionSpec spec, String operator) {
        Long singleJobDefinitionId = null;
        if (EmptyValues.hasText(spec.getSingleJobCode())) {
            JobDefinitionView singleJob = definitionMappers.jobDefinition.selectByUniqueKey(
                    tenantId, spec.getSingleJobCode().trim());
            if (singleJob == null) {
                throw BizException.of(
                        ResultCode.NOT_FOUND,
                        ResultCode.NOT_FOUND.detailKey(),
                        "Managed Workflow Job not found: " + spec.getSingleJobCode());
            }
            singleJobDefinitionId = singleJob.getId();
        }
        WorkflowDefinitionUpsertParam param = new WorkflowDefinitionUpsertParam();
        param.setTenantId(tenantId);
        param.setWorkflowCode(spec.getWorkflowCode());
        param.setWorkflowName(spec.getWorkflowName());
        param.setWorkflowType(spec.getWorkflowType());
        WorkflowDefinitionEntity current =
                existingId == null ? null : definitionMappers.workflowDefinition.selectById(tenantId, existingId);
        if (current == null && singleJobDefinitionId != null) {
            current =
                    definitionMappers.workflowDefinition.selectBySingleJobDefinitionId(tenantId, singleJobDefinitionId);
        }
        String workflowCode = current == null ? spec.getWorkflowCode() : current.getWorkflowCode();
        param.setWorkflowCode(workflowCode);
        String scheduleType = populateWorkflowSettings(spec, current, param, singleJobDefinitionId, operator);
        definitionMappers.workflowDefinition.upsertWorkflowDefinition(param);

        WorkflowDefinitionEntity saved = current == null
                ? definitionMappers.workflowDefinition.selectByUniqueKey(tenantId, workflowCode, param.getVersion())
                : current;
        if (saved == null) {
            return;
        }
        Long defId = saved.getId();

        upsertWorkflowGraph(tenantId, defId, spec, existingId != null);

        boolean effectiveEnabled = current == null
                ? Boolean.TRUE.equals(param.getEnabled())
                : Boolean.TRUE.equals(Nullables.coalesce(spec.getEnabled(), current.getEnabled()));
        Boolean effectiveScheduleEnabled = resolveEffectiveScheduleEnabled(spec, current, param);
        if (effectiveEnabled || Boolean.TRUE.equals(effectiveScheduleEnabled)) {
            WorkflowNodeQuery workflowNodeQuery = WorkflowNodeQuery.ofDefinition(tenantId, defId, null);
            List<WorkflowNodeEntity> workflowNodes = definitionMappers.workflowNode.selectByQuery(workflowNodeQuery);
            workflowDagInspector.requireExecutableJobReferences(tenantId, workflowNodes);
        }

        int nextVersion = current == null ? 1 : current.getVersion() + 1;
        if (current != null) {
            bumpWorkflowDefinitionVersion(tenantId, spec, current, param, scheduleType, defId);
        }
        WorkflowDefinitionSaveRequest snapshot = buildWorkflowVersionSnapshot(tenantId, spec, param, scheduleType);
        WorkflowVersionSnapshotCommand snapshotCommand = buildSnapshotCommand(
                tenantId,
                defId,
                workflowCode,
                nextVersion,
                new WorkflowSnapshotDetails(snapshot, effectiveScheduleEnabled, operator));
        workflowWriteSupport.appendVersionSnapshot(snapshotCommand);
    }

    private String populateWorkflowSettings(
            WorkflowDefinitionSpec spec,
            WorkflowDefinitionEntity current,
            WorkflowDefinitionUpsertParam param,
            Long singleJobDefinitionId,
            String operator) {
        param.setVersion(current == null ? 1 : current.getVersion());
        param.setEnabled(spec.getEnabled() != null && spec.getEnabled());
        param.setSingleJobDefinitionId(singleJobDefinitionId);
        param.setScheduleEnabled(scheduleEnabledForUpsert(spec, current));
        String scheduleType = Nullables.coalesce(spec.getScheduleType(), "MANUAL");
        param.setScheduleType(scheduleType);
        param.setScheduleExpr(spec.getScheduleExpr());
        param.setTimezone(Nullables.coalesce(spec.getTimezone(), CommonConstants.DEFAULT_TIMEZONE_ID));
        String requestedTriggerMode = spec.getTriggerMode();
        String defaultTriggerMode =
                switch (scheduleType) {
                    case "CRON", "FIXED_RATE" -> "SCHEDULED";
                    case "EVENT" -> "EVENT";
                    default -> "MANUAL";
                };
        String resolvedTriggerMode = Nullables.coalesce(requestedTriggerMode, defaultTriggerMode);
        param.setTriggerMode(resolvedTriggerMode);
        param.setCalendarCode(spec.getCalendarCode());
        param.setDependsOnJobCode(spec.getDependsOnJobCode());
        param.setCreatedBy(operator);
        param.setUpdatedBy(operator);
        return scheduleType;
    }

    private void bumpWorkflowDefinitionVersion(
            String tenantId,
            WorkflowDefinitionSpec spec,
            WorkflowDefinitionEntity current,
            WorkflowDefinitionUpsertParam param,
            String scheduleType,
            Long defId) {
        WorkflowDefinitionVersionUpdateParam versionedUpdate = WorkflowDefinitionVersionUpdateParam.builder()
                .tenantId(tenantId)
                .id(defId)
                .expectedVersion(current.getVersion())
                .workflowName(Nullables.coalesce(spec.getWorkflowName(), current.getWorkflowName()))
                .workflowType(Nullables.coalesce(spec.getWorkflowType(), current.getWorkflowType()))
                .enabled(Nullables.coalesce(spec.getEnabled(), current.getEnabled()))
                .scheduleEnabled(spec.getScheduleEnabled())
                .scheduleType(scheduleType)
                .scheduleExpr(spec.getScheduleExpr())
                .timezone(param.getTimezone())
                .triggerMode(param.getTriggerMode())
                .calendarCode(spec.getCalendarCode())
                .dependsOnJobCode(spec.getDependsOnJobCode())
                .description(current.getDescription())
                .build();
        int rows = definitionMappers.workflowDefinition.updateAndBumpVersion(versionedUpdate);
        if (rows == 0) {
            throw BizException.of(
                    ResultCode.CONFLICT,
                    "error.workflow_full_update.version_conflict",
                    current.getVersion(),
                    current.getVersion());
        }
    }

    private record WorkflowSnapshotDetails(
            WorkflowDefinitionSaveRequest body, Boolean scheduleEnabled, String operator) {}

    private WorkflowVersionSnapshotCommand buildSnapshotCommand(
            String tenantId, Long defId, String workflowCode, int nextVersion, WorkflowSnapshotDetails details) {
        return WorkflowVersionSnapshotCommand.builder()
                .tenantId(tenantId)
                .definitionId(defId)
                .workflowCode(workflowCode)
                .version(nextVersion)
                .body(details.body())
                .scheduleEnabled(details.scheduleEnabled())
                .savedBy(details.operator())
                .build();
    }

    /** 新定义按显式值或默认关闭落库；已有定义只在配置包显式给出时写开关，避免 upsert 覆盖并发暂停。 */
    private static Boolean scheduleEnabledForUpsert(WorkflowDefinitionSpec spec, WorkflowDefinitionEntity current) {
        if (current == null) {
            return Boolean.TRUE.equals(spec.getScheduleEnabled());
        }
        return spec.getScheduleEnabled();
    }

    /** 省略开关列时沿用当前值，供入图校验和版本快照使用。 */
    private static Boolean resolveEffectiveScheduleEnabled(
            WorkflowDefinitionSpec spec, WorkflowDefinitionEntity current, WorkflowDefinitionUpsertParam param) {
        if (current == null) {
            return param.getScheduleEnabled();
        }
        return Nullables.coalesce(spec.getScheduleEnabled(), current.getScheduleEnabled());
    }

    /** 图的替换与节点/边写入保持在调用方同一事务中，随后仍由定义 CAS 决定整体提交。 */
    private void upsertWorkflowGraph(
            String tenantId, Long defId, WorkflowDefinitionSpec spec, boolean replaceExistingGraph) {
        if (spec.getNodes() != null) {
            // 旧图删除后无法再恢复掩码；先按目标租户和定义读取，不改写共享的多租户输入 spec。
            Map<String, String> existingNodeParams =
                    replaceExistingGraph ? workflowWriteSupport.readNodeParams(tenantId, defId) : Map.of();
            if (replaceExistingGraph) {
                definitionMappers.workflowNode.deleteByWorkflowDefinitionId(defId);
                definitionMappers.workflowEdge.deleteByWorkflowDefinitionId(defId);
            }
            for (WorkflowDefinitionSpec.NodeSpec nodeSpec : spec.getNodes()) {
                WorkflowNodeUpsertParam nodeParam = new WorkflowNodeUpsertParam();
                nodeParam.setTenantId(tenantId);
                nodeParam.setWorkflowDefinitionId(defId);
                String nodeCode = nodeSpec.getNodeCode();
                nodeParam.setNodeCode(nodeCode);
                nodeParam.setNodeName(nodeSpec.getNodeName());
                nodeParam.setNodeType(nodeSpec.getNodeType());
                nodeParam.setRelatedJobCode(nodeSpec.getRelatedJobCode());
                nodeParam.setWorkerGroup(nodeSpec.getWorkerGroup());
                nodeParam.setWindowCode(nodeSpec.getWindowCode());
                nodeParam.setNodeOrder(nodeSpec.getNodeOrder());
                nodeParam.setRetryPolicy(nodeSpec.getRetryPolicy());
                nodeParam.setRetryMaxCount(nodeSpec.getRetryMaxCount());
                nodeParam.setTimeoutSeconds(nodeSpec.getTimeoutSeconds());
                String submittedNodeParams = nodeSpec.getNodeParams();
                String storedNodeParams = existingNodeParams.get(nodeCode);
                String resolvedNodeParams = TenantConfigMaskedParameters.resolve(submittedNodeParams, storedNodeParams);
                FileArrivalChannelNodeValidation.validate(nodeSpec.getNodeType(), resolvedNodeParams);
                nodeParam.setNodeParams(resolvedNodeParams);
                nodeParam.setCrossDayDependencies(nodeSpec.getCrossDayDependencies());
                nodeParam.setCrossDayDependencyTimeoutSeconds(nodeSpec.getCrossDayDependencyTimeoutSeconds());
                nodeParam.setEnabled(Nullables.coalesce(nodeSpec.getEnabled(), true));
                definitionMappers.workflowNode.upsertWorkflowNode(nodeParam);
            }
            if (spec.getEdges() != null) {
                for (WorkflowDefinitionSpec.EdgeSpec edgeSpec : spec.getEdges()) {
                    WorkflowEdgeUpsertParam edgeParam = new WorkflowEdgeUpsertParam();
                    edgeParam.setTenantId(tenantId);
                    edgeParam.setWorkflowDefinitionId(defId);
                    edgeParam.setFromNodeCode(edgeSpec.getFromNodeCode());
                    edgeParam.setToNodeCode(edgeSpec.getToNodeCode());
                    edgeParam.setEdgeType(Nullables.coalesce(edgeSpec.getEdgeType(), "NORMAL"));
                    edgeParam.setConditionExpr(edgeSpec.getConditionExpr());
                    edgeParam.setEnabled(Nullables.coalesce(edgeSpec.getEnabled(), true));
                    definitionMappers.workflowEdge.upsertWorkflowEdge(edgeParam);
                }
            }
        }
    }
}
