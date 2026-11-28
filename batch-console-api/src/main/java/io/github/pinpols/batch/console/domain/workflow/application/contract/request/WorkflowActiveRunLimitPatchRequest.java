package io.github.pinpols.batch.console.domain.workflow.application.contract.request;

import lombok.Data;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** 更新 Workflow 定义级活跃运行上限（1..64）请求。 */
@Data
public class WorkflowActiveRunLimitPatchRequest {

    @NotBlank(message = "tenantId must not be blank")
    private String tenantId;

    @NotNull(message = "maxActiveRunsPerBizDate must not be null")
    @Min(value = 1, message = "maxActiveRunsPerBizDate must be between 1 and 64")
    @Max(value = 64, message = "maxActiveRunsPerBizDate must be between 1 and 64")
    private Integer maxActiveRunsPerBizDate;
}
