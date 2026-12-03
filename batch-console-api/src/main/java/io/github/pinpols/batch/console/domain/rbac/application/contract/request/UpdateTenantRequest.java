package io.github.pinpols.batch.console.domain.rbac.application.contract.request;

import lombok.Data;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Data
public class UpdateTenantRequest {

    @NotBlank
    @Size(max = 256)
    private String tenantName;

    @Size(max = 512)
    private String description;

    /** 是否允许本租户在无专属 ONLINE Worker 时回退到平台共享 Worker 池；null 表示保持原值。 */
    @Nullable
    private Boolean allowSharedWorkerFallback;
}
