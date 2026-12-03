package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.orchestrator.application.service.governance.AlertEventService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowGraphValidator;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowValidationResult;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowValidationResult.ValidationIssue;
import io.github.pinpols.batch.orchestrator.config.WorkflowValidatorReconcileProperties;
import io.github.pinpols.batch.orchestrator.domain.command.AlertEmitCommand;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowDefinitionMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("工作流定义对账负责按租户校验和隔离单条失败")
class WorkflowValidatorReconcilerTest {

    @Mock
    private WorkflowDefinitionMapper workflowDefinitionMapper;

    @Mock
    private WorkflowGraphValidator validator;

    @Mock
    private AlertEventService alertEventService;

    @Mock
    private OrchestratorGracefulShutdown gracefulShutdown;

    @Test
    @DisplayName("优雅停机期间不扫描工作流定义")
    void shouldSkipScan_whenApplicationIsDraining() {
        WorkflowValidatorReconcileProperties properties = new WorkflowValidatorReconcileProperties();
        WorkflowValidatorReconciler reconciler = new WorkflowValidatorReconciler(
                workflowDefinitionMapper, validator, alertEventService, properties, gracefulShutdown);
        when(gracefulShutdown.isDraining()).thenReturn(true);

        reconciler.scheduledReconcile();

        verifyNoInteractions(workflowDefinitionMapper, validator, alertEventService);
    }

    @Test
    @DisplayName("忽略无效扫描行并在单条校验失败后继续对账，告警保留所属租户")
    void shouldContinueInCorrectTenant_whenOneDefinitionFailsValidation() {
        WorkflowValidatorReconcileProperties properties = new WorkflowValidatorReconcileProperties();
        WorkflowValidatorReconciler reconciler = new WorkflowValidatorReconciler(
                workflowDefinitionMapper, validator, alertEventService, properties, gracefulShutdown);
        when(workflowDefinitionMapper.selectAllEnabled(properties.getBatchSize()))
                .thenReturn(Arrays.asList(
                        null,
                        definition(null, "tenant-a", "missing-id"),
                        definition(1L, "", "missing-tenant"),
                        definition(2L, "tenant-a", "validation-unavailable"),
                        definition(3L, "tenant-b", "calendar-disabled"),
                        definition(4L, "tenant-c", "valid-definition")));
        List<String> validationTenants = new ArrayList<>();
        when(validator.validate(2L)).thenAnswer(invocation -> {
            validationTenants.add(RlsTenantContextHolder.get());
            throw new IllegalStateException("validation unavailable");
        });
        ValidationIssue issue = new ValidationIssue("CALENDAR_DISABLED", "ERROR", null, "calendar disabled", Map.of());
        when(validator.validate(3L)).thenAnswer(invocation -> {
            validationTenants.add(RlsTenantContextHolder.get());
            return new WorkflowValidationResult(List.of(issue), List.of());
        });
        when(validator.validate(4L)).thenAnswer(invocation -> {
            validationTenants.add(RlsTenantContextHolder.get());
            return WorkflowValidationResult.clean();
        });
        List<AlertEmitCommand> emitted = new ArrayList<>();
        List<String> alertTenants = new ArrayList<>();
        doAnswer(invocation -> {
                    emitted.add(invocation.getArgument(0));
                    alertTenants.add(RlsTenantContextHolder.get());
                    return null;
                })
                .when(alertEventService)
                .emit(any(AlertEmitCommand.class));

        RlsTenantContextHolder.runWithTenant("caller-tenant", () -> {
            reconciler.scheduledReconcile();
            String restoredTenant = RlsTenantContextHolder.get();
            assertThat(restoredTenant).isEqualTo("caller-tenant");
        });

        assertThat(validationTenants).containsExactly("tenant-a", "tenant-b", "tenant-c");
        assertThat(alertTenants).containsExactly("tenant-b");
        assertThat(emitted).singleElement().satisfies(alert -> {
            assertThat(alert.tenantId()).isEqualTo("tenant-b");
            assertThat(alert.alertType()).isEqualTo("WORKFLOW_DEFINITION_INVALID");
            assertThat(alert.resourceKey()).isEqualTo("tenant-b:3");
            assertThat(alert.detailJson()).contains("CALENDAR_DISABLED");
        });
    }

    private WorkflowDefinitionView definition(Long id, String tenantId, String workflowCode) {
        return new WorkflowDefinitionView(id, tenantId, workflowCode, workflowCode, "DAG", 1, true, null, "CAL");
    }
}
