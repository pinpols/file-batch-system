package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

public record ConsoleTenantResponse(
        Long id,
        String tenantId,
        String tenantName,
        String status,
        String description,
        String createdBy,
        String createdAt,
        String updatedAt,
        Boolean allowSharedWorkerFallback) {

    public ConsoleTenantResponse(
            Long id,
            String tenantId,
            String tenantName,
            String status,
            String description,
            String createdBy,
            String createdAt,
            String updatedAt) {
        this(id, tenantId, tenantName, status, description, createdBy, createdAt, updatedAt, Boolean.TRUE);
    }
}
