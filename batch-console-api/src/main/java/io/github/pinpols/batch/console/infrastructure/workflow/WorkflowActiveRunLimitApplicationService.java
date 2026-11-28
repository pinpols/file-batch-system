package io.github.pinpols.batch.console.infrastructure.workflow;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.application.realtime.ConsoleRealtimeEventPort;
import io.github.pinpols.batch.console.domain.audit.mapper.OperationAuditMapper;
import io.github.pinpols.batch.console.domain.audit.support.OperationAuditEvent;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowActiveRunLimitService;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowDefinitionService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowActiveRunLimitPatchRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowDefinitionDetailResponse;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowDefinitionMapper;

/**
 * Workflow 定义级活跃运行上限（ADR-050）设置服务。
 *
 * <p>降额在 {@code READ COMMITTED} 事务内先以 {@code FOR NO KEY UPDATE} 锁定同租户定义行，
 * 与 Orchestrator 占槽的 {@code FOR SHARE} 串行化，再检查高号活跃槽并同事务写审计。
 */
@Service
@RequiredArgsConstructor
public class WorkflowActiveRunLimitApplicationService implements WorkflowActiveRunLimitService {

    private static final String ERR_WORKFLOW_NOT_FOUND = "Workflow definition not found: ";
    private static final String REALTIME_TOPIC = "workflow-definitions";

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowDefinitionService workflowDefinitionService;
    private final ConsoleTenantGuard tenantGuard;
    private final OperationAuditMapper operationAuditMapper;
    private final ConsoleConfigCacheInvalidationService cacheInvalidationService;
    private final ConsoleRealtimeEventPort domainEventPublisher;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public WorkflowDefinitionDetailResponse updateActiveRunLimit(
            Long id, WorkflowActiveRunLimitPatchRequest request, String operator) {
        String resolvedTenant = tenantGuard.resolveTenant(request.getTenantId());
        WorkflowDefinitionEntity definition = Preconditions.requireFound(
                definitionMapper.selectByIdForNoKeyUpdate(resolvedTenant, id), ERR_WORKFLOW_NOT_FOUND + id);
        int previousLimit = Nullables.coalesce(definition.getMaxActiveRunsPerBizDate(), 1);
        int targetLimit = request.getMaxActiveRunsPerBizDate();
        if (targetLimit == previousLimit) {
            return workflowDefinitionService.getById(id, resolvedTenant);
        }
        if (targetLimit < previousLimit) {
            Integer occupiedSlot = definitionMapper.selectMaxOccupiedActiveSlotAbove(resolvedTenant, id, targetLimit);
            if (occupiedSlot != null) {
                throw BizException.of(
                        ResultCode.STATE_CONFLICT,
                        "error.workflow.active_run_limit_downgrade_conflict",
                        targetLimit,
                        occupiedSlot);
            }
        }
        definitionMapper.updateActiveRunLimit(resolvedTenant, id, targetLimit, operator);
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("workflowDefinitionId", id);
        auditPayload.put("workflowCode", definition.getWorkflowCode());
        auditPayload.put("previousLimit", previousLimit);
        auditPayload.put("newLimit", targetLimit);
        OperationAuditEvent auditEvent = OperationAuditEvent.builder()
                .tenantId(resolvedTenant)
                .aggregateType("WORKFLOW_DEFINITION")
                .aggregateId(String.valueOf(id))
                .action("WORKFLOW_ACTIVE_RUN_LIMIT_UPDATE")
                .operatorId(operator)
                .result("SUCCESS")
                .paramsJson(JsonUtils.toJson(auditPayload))
                .eventVersion(1)
                .createdAt(BatchDateTimeSupport.utcNow())
                .build();
        operationAuditMapper.insert(auditEvent);
        cacheInvalidationService.evictWorkflowDefinition(resolvedTenant, definition.getWorkflowCode());
        domainEventPublisher.publishChanged(resolvedTenant, REALTIME_TOPIC, "workflow-active-run-limit-updated");
        return workflowDefinitionService.getById(id, resolvedTenant);
    }
}
