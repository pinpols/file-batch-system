package io.github.pinpols.batch.console.infrastructure.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.application.realtime.ConsoleRealtimeEventPort;
import io.github.pinpols.batch.console.domain.audit.mapper.OperationAuditMapper;
import io.github.pinpols.batch.console.domain.audit.support.OperationAuditEvent;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowDefinitionService;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowActiveRunLimitPatchRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowDefinitionDetailResponse;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowDefinitionMapper;

/**
 * 守护:Workflow 定义级活跃运行上限(ADR-050)的设置路径。
 *
 * <p>覆盖无变更短路、空上限回退默认 1、降额与高编号活跃槽冲突、以及成功写入后的审计/缓存失效/实时事件。
 */
@DisplayName("Workflow 活跃运行上限设置: 短路、默认值、降额冲突与成功副作用")
@ExtendWith(MockitoExtension.class)
class WorkflowActiveRunLimitApplicationServiceTest {

    private static final long DEFINITION_ID = 42L;
    private static final String TENANT_ID = "tenant-a";
    private static final String WORKFLOW_CODE = "wf-a";
    private static final String OPERATOR = "admin-a";

    @Mock
    private WorkflowDefinitionMapper definitionMapper;

    @Mock
    private WorkflowDefinitionService workflowDefinitionService;

    @Mock
    private ConsoleTenantGuard tenantGuard;

    @Mock
    private OperationAuditMapper operationAuditMapper;

    @Mock
    private ConsoleConfigCacheInvalidationService cacheInvalidationService;

    @Mock
    private ConsoleRealtimeEventPort domainEventPublisher;

    @InjectMocks
    private WorkflowActiveRunLimitApplicationService service;

    @Test
    @DisplayName("目标上限与当前一致时不写库、不审计、不发事件，直接返回详情")
    void shouldReturnDetailWithoutSideEffects_whenTargetEqualsCurrentLimit() {
        WorkflowDefinitionDetailResponse detail = detail(2);
        stubDefinition(definition(2), detail);

        WorkflowDefinitionDetailResponse result = service.updateActiveRunLimit(DEFINITION_ID, request(2), OPERATOR);

        assertThat(result).isSameAs(detail);
        verify(definitionMapper, never()).updateActiveRunLimit(anyString(), anyLong(), anyInt(), anyString());
        verify(operationAuditMapper, never()).insert(any());
        verify(cacheInvalidationService, never()).evictWorkflowDefinition(anyString(), anyString());
        verify(domainEventPublisher, never()).publishChanged(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("历史空上限按默认 1 比较，目标 1 不触发写库")
    void shouldTreatNullCurrentLimitAsDefaultOne_whenTargetIsOne() {
        WorkflowDefinitionDetailResponse detail = detail(1);
        stubDefinition(definition(null), detail);

        WorkflowDefinitionDetailResponse result = service.updateActiveRunLimit(DEFINITION_ID, request(1), OPERATOR);

        assertThat(result).isSameAs(detail);
        verify(definitionMapper, never()).updateActiveRunLimit(anyString(), anyLong(), anyInt(), anyString());
    }

    @Test
    @DisplayName("降额时存在超过目标上限的活跃槽，抛 STATE_CONFLICT 且不写库")
    void shouldRejectDowngrade_whenHigherSlotIsOccupied() {
        when(tenantGuard.resolveTenant(TENANT_ID)).thenReturn(TENANT_ID);
        when(definitionMapper.selectByIdForNoKeyUpdate(TENANT_ID, DEFINITION_ID))
                .thenReturn(definition(3));
        when(definitionMapper.selectMaxOccupiedActiveSlotAbove(TENANT_ID, DEFINITION_ID, 2))
                .thenReturn(3);

        assertThatThrownBy(() -> service.updateActiveRunLimit(DEFINITION_ID, request(2), OPERATOR))
                .isInstanceOfSatisfying(BizException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(ResultCode.STATE_CONFLICT);
                    assertThat(error.getMessageKey()).isEqualTo("error.workflow.active_run_limit_downgrade_conflict");
                    assertThat(error.getMessageArgs()).containsExactly(2, 3);
                });
        verify(definitionMapper, never()).updateActiveRunLimit(anyString(), anyLong(), anyInt(), anyString());
        verify(operationAuditMapper, never()).insert(any());
    }

    @Test
    @DisplayName("降额但无高编号活跃槽时正常写入并记录审计")
    void shouldApplyDowngrade_whenNoHigherSlotIsOccupied() {
        WorkflowDefinitionDetailResponse detail = detail(2);
        stubDefinition(definition(3), detail);
        when(definitionMapper.selectMaxOccupiedActiveSlotAbove(TENANT_ID, DEFINITION_ID, 2))
                .thenReturn(null);

        WorkflowDefinitionDetailResponse result = service.updateActiveRunLimit(DEFINITION_ID, request(2), OPERATOR);

        assertThat(result).isSameAs(detail);
        verify(definitionMapper).updateActiveRunLimit(TENANT_ID, DEFINITION_ID, 2, OPERATOR);
    }

    @Test
    @DisplayName("提升上限需写入、审计、失效缓存并发布实时事件")
    void shouldUpdateLimitWithAuditCacheEvictionAndRealtimeEvent_whenUpgrading() {
        WorkflowDefinitionDetailResponse detail = detail(4);
        stubDefinition(definition(2), detail);

        WorkflowDefinitionDetailResponse result = service.updateActiveRunLimit(DEFINITION_ID, request(4), OPERATOR);

        assertThat(result).isSameAs(detail);
        verify(definitionMapper).updateActiveRunLimit(TENANT_ID, DEFINITION_ID, 4, OPERATOR);
        verify(definitionMapper, never()).selectMaxOccupiedActiveSlotAbove(anyString(), anyLong(), anyInt());

        ArgumentCaptor<OperationAuditEvent> auditCaptor = ArgumentCaptor.forClass(OperationAuditEvent.class);
        verify(operationAuditMapper).insert(auditCaptor.capture());
        OperationAuditEvent audit = auditCaptor.getValue();
        assertThat(audit.tenantId()).isEqualTo(TENANT_ID);
        assertThat(audit.aggregateType()).isEqualTo("WORKFLOW_DEFINITION");
        assertThat(audit.aggregateId()).isEqualTo(String.valueOf(DEFINITION_ID));
        assertThat(audit.action()).isEqualTo("WORKFLOW_ACTIVE_RUN_LIMIT_UPDATE");
        assertThat(audit.operatorId()).isEqualTo(OPERATOR);
        assertThat(audit.result()).isEqualTo("SUCCESS");
        assertThat(audit.paramsJson())
                .contains("\"workflowDefinitionId\":42")
                .contains("\"workflowCode\":\"wf-a\"")
                .contains("\"previousLimit\":2")
                .contains("\"newLimit\":4");

        verify(cacheInvalidationService).evictWorkflowDefinition(TENANT_ID, WORKFLOW_CODE);
        verify(domainEventPublisher)
                .publishChanged(TENANT_ID, "workflow-definitions", "workflow-active-run-limit-updated");
    }

    private void stubDefinition(WorkflowDefinitionEntity definition, WorkflowDefinitionDetailResponse detail) {
        when(tenantGuard.resolveTenant(TENANT_ID)).thenReturn(TENANT_ID);
        when(definitionMapper.selectByIdForNoKeyUpdate(TENANT_ID, DEFINITION_ID))
                .thenReturn(definition);
        when(workflowDefinitionService.getById(DEFINITION_ID, TENANT_ID)).thenReturn(detail);
    }

    private WorkflowActiveRunLimitPatchRequest request(int limit) {
        WorkflowActiveRunLimitPatchRequest request = new WorkflowActiveRunLimitPatchRequest();
        request.setTenantId(TENANT_ID);
        request.setMaxActiveRunsPerBizDate(limit);
        return request;
    }

    private WorkflowDefinitionEntity definition(Integer currentLimit) {
        WorkflowDefinitionEntity definition = new WorkflowDefinitionEntity();
        definition.setId(DEFINITION_ID);
        definition.setTenantId(TENANT_ID);
        definition.setWorkflowCode(WORKFLOW_CODE);
        definition.setMaxActiveRunsPerBizDate(currentLimit);
        return definition;
    }

    private WorkflowDefinitionDetailResponse detail(int limit) {
        return WorkflowDefinitionDetailResponse.builder()
                .id(DEFINITION_ID)
                .tenantId(TENANT_ID)
                .workflowCode(WORKFLOW_CODE)
                .maxActiveRunsPerBizDate(limit)
                .build();
    }
}
