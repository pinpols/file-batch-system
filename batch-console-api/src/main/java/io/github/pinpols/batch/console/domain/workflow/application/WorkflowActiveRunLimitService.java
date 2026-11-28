package io.github.pinpols.batch.console.domain.workflow.application;

import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowActiveRunLimitPatchRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowDefinitionDetailResponse;

/** Workflow 定义级活跃运行上限（1..64）设置应用接口。 */
public interface WorkflowActiveRunLimitService {

    WorkflowDefinitionDetailResponse updateActiveRunLimit(
            Long id, WorkflowActiveRunLimitPatchRequest request, String operator);
}
