package io.github.pinpols.batch.console.domain.workflow.application.contract.response;

import java.time.Instant;
import java.util.List;

import lombok.Builder;

@Builder
public record WorkflowDefinitionDetailResponse(
        Long id,
        String tenantId,
        String workflowCode,
        String workflowName,
        String workflowType,
        Long singleJobDefinitionId,
        String scheduleType,
        String scheduleExpr,
        String timezone,
        String triggerMode,
        String calendarCode,
        String dependsOnJobCode,
        Integer version,
        Boolean enabled,
        String description,
        Instant createdAt,
        Instant updatedAt,
        List<ConsoleWorkflowNodeResponse> nodes,
        List<ConsoleWorkflowEdgeResponse> edges,
        Integer maxActiveRunsPerBizDate) {

    public WorkflowDefinitionDetailResponse(
            Long id,
            String tenantId,
            String workflowCode,
            String workflowName,
            String workflowType,
            Long singleJobDefinitionId,
            String scheduleType,
            String scheduleExpr,
            String timezone,
            String triggerMode,
            String calendarCode,
            String dependsOnJobCode,
            Integer version,
            Boolean enabled,
            String description,
            Instant createdAt,
            Instant updatedAt,
            List<ConsoleWorkflowNodeResponse> nodes,
            List<ConsoleWorkflowEdgeResponse> edges) {
        this(
                id,
                tenantId,
                workflowCode,
                workflowName,
                workflowType,
                singleJobDefinitionId,
                scheduleType,
                scheduleExpr,
                timezone,
                triggerMode,
                calendarCode,
                dependsOnJobCode,
                version,
                enabled,
                description,
                createdAt,
                updatedAt,
                nodes,
                edges,
                1);
    }
}
