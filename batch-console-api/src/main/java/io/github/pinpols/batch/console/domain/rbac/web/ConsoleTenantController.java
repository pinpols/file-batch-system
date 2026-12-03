package io.github.pinpols.batch.console.domain.rbac.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService.BatchCreateTenantCommand;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService.ConfigInitOption;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService.CreateTenantCommand;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantApplicationService.TenantSpec;
import io.github.pinpols.batch.console.application.rbac.ConsoleTenantReadinessService;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.BatchCreateTenantRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.CreateTenantRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.UpdateTenantRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.BatchCreateTenantsResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTenantResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ProvisionTenantResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.TenantReadinessResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.Idempotent;

/**
 * 租户管理 REST 端点。
 *
 * <p>租户是系统的基本隔离单元，需先在此创建租户，再通过 tenant-init API 推送配置。
 */
@RestController
@Validated
@RequestMapping("/api/console/tenants")
@RequiredArgsConstructor
@Idempotent
public class ConsoleTenantController {

    private final ConsoleTenantApplicationService tenantService;
    private final ConsoleTenantReadinessService readinessService;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public CommonResponse<PageResponse<ConsoleTenantResponse>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int pageNo,
            @RequestParam(defaultValue = "20") int pageSize) {
        PageRequest pageRequest = new PageRequest(pageNo, pageSize);
        return responseFactory.success(tenantService.listTenants(keyword, status, pageRequest));
    }

    @GetMapping("/{tenantId}")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN)
    public CommonResponse<ConsoleTenantResponse> get(@PathVariable String tenantId) {
        return responseFactory.success(tenantService.getTenant(tenantId));
    }

    /**
     * 租户就绪自检(只读):扫该租户 template / channel / queue / job 配置闭环,返回 blocking / warning 清单。
     *
     * <p>ADR-026 dry-run 边界:本端点只看「配置完整性 / 会不会跑」(模板关键字段空、渠道凭据缺、queue_code 悬空),
     * **不看**业务结果对不对(不执行取数、不比对数据),落在 ADR-026 √ 一侧。
     */
    @GetMapping("/{tenantId}/readiness")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN)
    public CommonResponse<TenantReadinessResponse> readiness(@PathVariable String tenantId) {
        return responseFactory.success(readinessService.check(tenantId));
    }

    @PostMapping
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @AuditAction(
            action = "tenant.create",
            aggregateType = "tenant",
            aggregateId = "#request.tenantId",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<ProvisionTenantResponse> create(
            @Validated @RequestBody CreateTenantRequest request, Authentication authentication) {
        CreateTenantCommand createCommand = new CreateTenantCommand(
                request.getTenantId(),
                request.getTenantName(),
                request.getDescription(),
                request.getUsername(),
                request.getPassword(),
                resolveOperator(authentication),
                request.getAllowSharedWorkerFallback());
        ConfigInitOption initOption = new ConfigInitOption(request.getInitConfigFrom(), request.getInitMode());
        return responseFactory.success(tenantService.provisionTenant(createCommand, initOption));
    }

    @PostMapping("/batch")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @AuditAction(action = "tenant.batchCreate", aggregateType = "tenant", recordParams = false)
    public CommonResponse<BatchCreateTenantsResponse> batchCreate(
            @Validated @RequestBody BatchCreateTenantRequest request, Authentication authentication) {
        String operator = resolveOperator(authentication);
        List<TenantSpec> specs = request.getTenants().stream()
                .map(s -> new TenantSpec(s.getTenantId(), s.getTenantName(), s.getDescription()))
                .toList();
        BatchCreateTenantCommand batchCommand =
                new BatchCreateTenantCommand(specs, request.getUsernamePrefix(), request.getPassword(), operator);
        ConfigInitOption initOption = new ConfigInitOption(request.getInitConfigFrom(), request.getInitMode());
        return responseFactory.success(tenantService.batchCreateTenants(batchCommand, initOption));
    }

    @PutMapping("/{tenantId}")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @AuditAction(
            action = "tenant.update",
            aggregateType = "tenant",
            aggregateId = "#tenantId",
            targetTenantParam = "#tenantId")
    public CommonResponse<ConsoleTenantResponse> update(
            @PathVariable String tenantId, @Validated @RequestBody UpdateTenantRequest request) {
        ConsoleTenantResponse updatedTenant = tenantService.updateTenant(
                tenantId, request.getTenantName(), request.getDescription(), request.getAllowSharedWorkerFallback());
        return responseFactory.success(updatedTenant);
    }

    @PostMapping("/{tenantId}/suspend")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @AuditAction(
            action = "tenant.suspend",
            aggregateType = "tenant",
            aggregateId = "#tenantId",
            targetTenantParam = "#tenantId")
    public CommonResponse<ConsoleTenantResponse> suspend(@PathVariable String tenantId) {
        return responseFactory.success(tenantService.suspendTenant(tenantId));
    }

    @PostMapping("/{tenantId}/activate")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @AuditAction(
            action = "tenant.activate",
            aggregateType = "tenant",
            aggregateId = "#tenantId",
            targetTenantParam = "#tenantId")
    public CommonResponse<ConsoleTenantResponse> activate(@PathVariable String tenantId) {
        return responseFactory.success(tenantService.activateTenant(tenantId));
    }

    private String resolveOperator(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal p) {
            return p.username();
        }
        return authentication != null ? authentication.getName() : "system";
    }
}
