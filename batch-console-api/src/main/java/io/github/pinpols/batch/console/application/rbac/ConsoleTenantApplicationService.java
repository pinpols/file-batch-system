package io.github.pinpols.batch.console.application.rbac;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchProfileSupport;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.PipelineRunStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.TenantStatus;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.console.application.config.ConsoleTenantConfigCopyService;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigBatchInitRequest.InitMode;
import io.github.pinpols.batch.console.application.contract.request.config.TenantConfigCopyRequest;
import io.github.pinpols.batch.console.application.contract.response.config.TenantConfigBatchInitResponse;
import io.github.pinpols.batch.console.application.ops.ConsoleTriggerProxyService;
import io.github.pinpols.batch.console.domain.file.mapper.FilePipelineMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.BatchCreateTenantsResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTenantResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ProvisionTenantResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.TenantReadinessResponse;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.param.ConsoleUserAccountInsertParam;
import io.github.pinpols.batch.console.domain.rbac.param.TenantUpsertParam;
import io.github.pinpols.batch.console.domain.rbac.support.ConsolePasswordHasher;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowRunMapper;
import io.github.pinpols.batch.console.support.naming.ReservedPrefixGuard;

@Service
@RequiredArgsConstructor
public class ConsoleTenantApplicationService {

    private static final List<String> ACTIVE_JOB_STATUSES = List.of(
            JobInstanceStatus.CREATED.code(),
            JobInstanceStatus.WAITING.code(),
            JobInstanceStatus.READY.code(),
            JobInstanceStatus.RUNNING.code(),
            JobInstanceStatus.PARTIAL_FAILED.code());
    private static final List<String> ACTIVE_PIPELINE_STATUSES = List.of(
            PipelineRunStatus.CREATED.code(), PipelineRunStatus.RUNNING.code(), PipelineRunStatus.COMPENSATING.code());
    private static final List<String> ACTIVE_WORKFLOW_STATUSES =
            List.of(WorkflowRunStatus.CREATED.code(), WorkflowRunStatus.RUNNING.code());

    private final TenantMapper tenantMapper;
    private final ConsoleUserAccountMapper userAccountMapper;
    private final ConsolePasswordHasher passwordHasher;
    private final JobInstanceMapper jobInstanceMapper;
    private final FilePipelineMapper filePipelineMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final ConsoleTriggerProxyService triggerProxyService;
    private final ConsoleTenantConfigCopyService configCopyService;
    private final ConsoleTenantReadinessService readinessService;
    private final ConsoleTenantGuard tenantGuard;
    // bypassMode=true(本地/E2E)时关守卫,允许 e2e-/test- 前缀;production 时拒绝
    private final Environment environment;

    public record CreateTenantCommand(
            String tenantId,
            String tenantName,
            String description,
            String username,
            String plainPassword,
            String operator,
            Boolean allowSharedWorkerFallback) {

        public CreateTenantCommand(
                String tenantId,
                String tenantName,
                String description,
                String username,
                String plainPassword,
                String operator) {
            this(tenantId, tenantName, description, username, plainPassword, operator, Boolean.TRUE);
        }
    }

    public record TenantSpec(String tenantId, String tenantName, String description) {}

    public record BatchCreateTenantCommand(
            List<TenantSpec> tenants, String usernamePrefix, String plainPassword, String operator) {}

    /** sourceTenantId 为 null/blank 表示不复制配置；mode 为 null 时落 SKIP_EXISTING 默认。 */
    public record ConfigInitOption(String sourceTenantId, InitMode mode) {
        public boolean enabled() {
            return EmptyValues.isNotBlank(sourceTenantId);
        }
    }

    /**
     * 永远从「租户切换列表」隐藏的 tenant_id:
     *
     * <ul>
     *   <li>{@code default} — V55 seed 的「配置模板」库,新租户初始化时复制 queue/window/calendar/template,**不是业务租户**。
     *   <li>{@code default-tenant} — V42 演示账号 + V50 自动回填的孤儿;V51 已删账号, V148 在无引用时自动清表,残留场景作为防御性回退。
     * </ul>
     *
     * <p>注:{@code system} 保留(管理员需要切到此租户管理跨租户配置),由 FE 按角色决定是否展示。
     */
    private static final Set<String> HIDDEN_TENANT_IDS = CommonConstants.HIDDEN_TENANT_IDS;

    public PageResponse<ConsoleTenantResponse> listTenants(String keyword, String status, PageRequest pageRequest) {
        // SEC(跨租户越权修复):租户角色(TENANT_ADMIN / TENANT_USER)只能枚举自身租户,不能列全部;
        // 全局角色(ADMIN / AUDITOR)返回 null 作用域 → 保留原全量查询。
        String tenantScope = tenantGuard.currentTenantScopeOrNull();
        if (tenantScope != null) {
            TenantRow row = tenantMapper.selectByTenantId(tenantScope);
            List<ConsoleTenantResponse> scoped = row == null
                    ? List.of()
                    : Stream.of(row)
                            .map(this::toResponse)
                            .filter(t -> !HIDDEN_TENANT_IDS.contains(t.tenantId()))
                            .toList();
            return new PageResponse<>(scoped.size(), pageRequest.pageNo(), pageRequest.pageSize(), scoped);
        }
        List<TenantRow> rows = tenantMapper.selectByQuery(keyword, status, pageRequest);
        long total = tenantMapper.countByQuery(keyword, status);
        List<ConsoleTenantResponse> items = rows.stream()
                .map(this::toResponse)
                .filter(t -> !HIDDEN_TENANT_IDS.contains(t.tenantId()))
                .toList();
        // total 不精确扣 1:filter 后量级影响 ≤ HIDDEN_TENANT_IDS.size(),分页显示可接受,
        // 避免再发一次 count 查询。
        return new PageResponse<>(total, pageRequest.pageNo(), pageRequest.pageSize(), items);
    }

    public ConsoleTenantResponse getTenant(String tenantId) {
        // SEC(跨租户越权修复):非全局角色只能读自身租户,path tenantId 与 JWT 不符 → FORBIDDEN;
        // 全局角色(ADMIN / AUDITOR)可读任意租户。
        tenantGuard.assertTenantAllowed(tenantId);
        TenantRow tenantRow = tenantMapper.selectByTenantId(tenantId);
        TenantRow foundTenant = Preconditions.requireFound(tenantRow, "tenant not found: " + tenantId);
        return toResponse(foundTenant);
    }

    @Transactional
    public ConsoleTenantResponse createTenant(CreateTenantCommand cmd) {
        return createTenantInternal(cmd);
    }

    private ConsoleTenantResponse createTenantInternal(CreateTenantCommand cmd) {
        // 命名规范守卫双模式(2026-05-21):
        //   PROD:拒 test prefix(防 test 污染生产)
        //   NON-PROD:必须 test prefix 或 DEV_FIXTURE 白名单(ta/tb/tc/default-tenant),防无前缀 ID 残留无主
        // 之前用 bypassMode 判定会导致 local/e2e 完全跳过校验 → td/te/tx 等残留无主,cleanup 按 prefix 清不掉
        boolean productionMode = BatchProfileSupport.isProductionProfile(environment);
        ReservedPrefixGuard.checkTenantId(cmd.tenantId(), productionMode);
        if (tenantMapper.selectByTenantId(cmd.tenantId()) != null) {
            throw BizException.of(ResultCode.CONFLICT, "error.tenant.already_exists", cmd.tenantId());
        }
        if (userAccountMapper.selectByUsername(cmd.username()) != null) {
            throw BizException.of(ResultCode.CONFLICT, "error.username.already_exists", cmd.username());
        }
        String tenantId = cmd.tenantId();
        String tenantName = cmd.tenantName();
        String description = cmd.description();
        String username = cmd.username();
        String encodedPassword = passwordHasher.encode(cmd.plainPassword());
        String operator = cmd.operator();
        Boolean allowSharedWorkerFallback = cmd.allowSharedWorkerFallback();
        insertTenantWithAccount(
                tenantId, tenantName, description, username, encodedPassword, operator, allowSharedWorkerFallback);
        TenantRow createdTenant = tenantMapper.selectByTenantId(cmd.tenantId());
        return toResponse(createdTenant);
    }

    /**
     * 一键 provision 编排:建租户 →(可选)复制源租户默认配置 → 就绪自检,一次调用闭环返回。
     *
     * <p>{@code init} 为 null / disabled 时退化为「只建租户 + 就绪自检」,不复制配置(保持向后兼容)。 配置复制复用 {@code
     * batchCreateTenants} 同一条 {@code configCopyService.copy} 路径,不另起逻辑。
     */
    @Transactional
    public ProvisionTenantResponse provisionTenant(CreateTenantCommand cmd, ConfigInitOption init) {
        ConsoleTenantResponse tenant = createTenantInternal(cmd);
        TenantConfigBatchInitResponse configInit = null;
        if (init != null && init.enabled()) {
            TenantConfigCopyRequest copyRequest = new TenantConfigCopyRequest();
            copyRequest.setSourceTenantId(init.sourceTenantId());
            copyRequest.setTargetTenantIds(List.of(tenant.tenantId()));
            copyRequest.setMode(init.mode() != null ? init.mode() : InitMode.SKIP_EXISTING);
            String copyOperator = cmd.operator();
            UUID operationUuid = UUID.randomUUID();
            String operationId = operationUuid.toString();
            configInit = configCopyService.copy(copyRequest, copyOperator, operationId);
        }
        // 建完(并复制配置后)立即跑就绪自检,把「建租户→复制配置→就绪校验」收敛到一次响应。
        TenantReadinessResponse readiness = readinessService.check(tenant.tenantId());
        return new ProvisionTenantResponse(tenant, configInit, readiness);
    }

    @Transactional
    public BatchCreateTenantsResponse batchCreateTenants(BatchCreateTenantCommand cmd, ConfigInitOption init) {
        List<ConsoleTenantResponse> tenants = doBatchCreateTenants(cmd);
        TenantConfigBatchInitResponse configInit = null;
        if (init != null && init.enabled()) {
            TenantConfigCopyRequest copyRequest = new TenantConfigCopyRequest();
            copyRequest.setSourceTenantId(init.sourceTenantId());
            copyRequest.setTargetTenantIds(
                    tenants.stream().map(ConsoleTenantResponse::tenantId).toList());
            copyRequest.setMode(init.mode() != null ? init.mode() : InitMode.SKIP_EXISTING);
            String copyOperator = cmd.operator();
            UUID operationUuid = UUID.randomUUID();
            String operationId = operationUuid.toString();
            configInit = configCopyService.copy(copyRequest, copyOperator, operationId);
        }
        return new BatchCreateTenantsResponse(tenants, configInit);
    }

    private List<ConsoleTenantResponse> doBatchCreateTenants(BatchCreateTenantCommand cmd) {
        String prefix = cmd.usernamePrefix();
        // R7-A3-P1: 预检从 N 条单查改成 1 条 IN 查询；插入后 response 也 1 条批量取，整体 SELECT 数固定 = 2 + N。
        List<String> requestedTenantIds =
                cmd.tenants().stream().map(TenantSpec::tenantId).toList();
        Set<String> conflictingTenantIds = tenantMapper.selectByTenantIds(requestedTenantIds).stream()
                .map(TenantRow::tenantId)
                .collect(Collectors.toSet());
        for (TenantSpec spec : cmd.tenants()) {
            if (conflictingTenantIds.contains(spec.tenantId())) {
                throw BizException.of(ResultCode.CONFLICT, "error.tenant.already_exists", spec.tenantId());
            }
        }
        // 批量创建也走守卫,任一不合规整批拒绝(双模式由 productionProfile 判定)
        boolean productionMode = BatchProfileSupport.isProductionProfile(environment);
        for (TenantSpec spec : cmd.tenants()) {
            ReservedPrefixGuard.checkTenantId(spec.tenantId(), productionMode);
        }
        // username 单查暂保留（ConsoleUserAccountMapper 未暴露 batch 接口；命中冲突即拒绝整批）。
        for (TenantSpec spec : cmd.tenants()) {
            String username = prefix + spec.tenantId();
            if (userAccountMapper.selectByUsername(username) != null) {
                throw BizException.of(ResultCode.CONFLICT, "error.username.already_exists", username);
            }
        }
        String passwordHash = passwordHasher.encode(cmd.plainPassword());
        for (TenantSpec spec : cmd.tenants()) {
            insertTenantWithAccount(
                    spec.tenantId(),
                    spec.tenantName(),
                    spec.description(),
                    prefix + spec.tenantId(),
                    passwordHash,
                    cmd.operator());
        }
        Map<String, TenantRow> insertedRows = tenantMapper.selectByTenantIds(requestedTenantIds).stream()
                .collect(Collectors.toMap(TenantRow::tenantId, row -> row, (a, b) -> a));
        List<ConsoleTenantResponse> created = new ArrayList<>(cmd.tenants().size());
        for (TenantSpec spec : cmd.tenants()) {
            TenantRow row = insertedRows.get(spec.tenantId());
            if (row == null) {
                throw BizException.of(ResultCode.NOT_FOUND, "error.tenant.not_found", spec.tenantId());
            }
            created.add(toResponse(row));
        }
        return created;
    }

    public ConsoleTenantResponse updateTenant(String tenantId, String tenantName, String description) {
        return updateTenant(tenantId, tenantName, description, null);
    }

    public ConsoleTenantResponse updateTenant(
            String tenantId, String tenantName, String description, Boolean allowSharedWorkerFallback) {
        assertExists(tenantId);
        tenantMapper.update(tenantId, tenantName, description, allowSharedWorkerFallback);
        TenantRow updatedTenant = tenantMapper.selectByTenantId(tenantId);
        return toResponse(updatedTenant);
    }

    @Transactional
    public ConsoleTenantResponse suspendTenant(String tenantId) {
        assertExists(tenantId);
        assertNoActiveInstances(tenantId);
        // 先调远端 trigger pause(fail-fast,callOrThrow 失败即抛),成功后才改 console DB,
        // 避免「DB 已 commit 但 trigger runtime 未变」的状态分裂(P1-5)。
        triggerProxyService.pauseByTenant(tenantId);
        tenantMapper.updateStatus(tenantId, TenantStatus.SUSPENDED.code());
        TenantRow suspendedTenant = tenantMapper.selectByTenantId(tenantId);
        return toResponse(suspendedTenant);
    }

    private void assertNoActiveInstances(String tenantId) {
        long jobs = jobInstanceMapper.countByStatuses(tenantId, ACTIVE_JOB_STATUSES);
        long pipelines = filePipelineMapper.countByStatuses(tenantId, ACTIVE_PIPELINE_STATUSES);
        long workflows = workflowRunMapper.countByStatuses(tenantId, ACTIVE_WORKFLOW_STATUSES);
        long total = jobs + pipelines + workflows;
        if (total > 0) {
            throw BizException.of(
                    ResultCode.BUSINESS_ERROR,
                    ResultCode.BUSINESS_ERROR.detailKey(),
                    "cannot suspend tenant with active instances"
                            + " (jobs="
                            + jobs
                            + ", pipelines="
                            + pipelines
                            + ", workflows="
                            + workflows
                            + ")");
        }
    }

    @Transactional
    public ConsoleTenantResponse activateTenant(String tenantId) {
        assertExists(tenantId);
        // 先调远端 trigger resume(fail-fast,callOrThrow 失败即抛),成功后才改 console DB,
        // 避免「DB 已 commit 但 trigger runtime 未变」的状态分裂(P1-5)。
        triggerProxyService.resumeByTenant(tenantId);
        tenantMapper.updateStatus(tenantId, TenantStatus.ACTIVE.code());
        TenantRow activatedTenant = tenantMapper.selectByTenantId(tenantId);
        return toResponse(activatedTenant);
    }

    private void insertTenantWithAccount(
            String tenantId,
            String tenantName,
            String description,
            String username,
            String passwordHash,
            String operator) {
        insertTenantWithAccount(tenantId, tenantName, description, username, passwordHash, operator, Boolean.TRUE);
    }

    private void insertTenantWithAccount(
            String tenantId,
            String tenantName,
            String description,
            String username,
            String passwordHash,
            String operator,
            Boolean allowSharedWorkerFallback) {
        TenantUpsertParam param = new TenantUpsertParam();
        param.setTenantId(tenantId);
        param.setTenantName(tenantName);
        param.setStatus(TenantStatus.ACTIVE.code());
        param.setDescription(description);
        param.setCreatedBy(operator);
        param.setAllowSharedWorkerFallback(
                allowSharedWorkerFallback == null ? Boolean.TRUE : allowSharedWorkerFallback);
        tenantMapper.insert(param);
        // 2026-05 角色重设计:租户首账号必须是 TENANT_ADMIN,后续由它派生 TENANT_USER。
        // 若给 TENANT_USER,新租户没人能加员工,还需平台 ADMIN 额外介入,500 租户场景下不可持续。
        ConsoleUserAccountInsertParam consoleUserAccountInsertParam = ConsoleUserAccountInsertParam.builder()
                .tenantId(tenantId)
                .username(username)
                .displayName(tenantName)
                .passwordHash(passwordHash)
                .authoritiesCsv(ConsoleRoles.TENANT_ADMIN)
                .createdBy(operator)
                .build();
        userAccountMapper.insert(consoleUserAccountInsertParam);
    }

    private void assertExists(String tenantId) {
        TenantRow tenant = tenantMapper.selectByTenantId(tenantId);
        Preconditions.requireFound(tenant, "tenant not found: " + tenantId);
    }

    private ConsoleTenantResponse toResponse(TenantRow row) {
        String createdAtText = row.createdAt() == null ? null : String.valueOf(row.createdAt());
        String updatedAtText = row.updatedAt() == null ? null : String.valueOf(row.updatedAt());
        return new ConsoleTenantResponse(
                row.id(),
                row.tenantId(),
                row.tenantName(),
                row.status(),
                row.description(),
                row.createdBy(),
                createdAtText,
                updatedAtText,
                row.allowSharedWorkerFallback() == null ? Boolean.TRUE : row.allowSharedWorkerFallback());
    }
}
