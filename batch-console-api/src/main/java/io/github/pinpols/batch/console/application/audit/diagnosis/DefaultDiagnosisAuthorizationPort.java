package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordDetailResponse;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;

/**
 * 默认诊断主体与对象级授权端口实现（AI-SEC-01）。
 *
 * <p>执行四层 fail-closed 校验：
 *
 * <ol>
 *   <li>场景与对象类型白名单：仅放行 {@link DiagnosisScenario#JOB_FAILED}、{@link DiagnosisScenario#JOB_STUCK}
 *       与 {@link DiagnosisTargetType#JOB_INSTANCE}。
 *   <li>角色权限范围分级：仅具备作业实例只读权限的正式角色获得 {@link DiagnosisFieldScopes#BASIC_INSTANCE}；
 *       {@link DiagnosisFieldScopes#CLUSTER_DEEP} 严格限定仅对 {@link ConsoleRoles#ADMIN} 开放，对齐
 *       {@code ConsoleClusterDiagnosticController}。
 *   <li>对象归属与租户核验：经 {@link ConsoleQueryApplicationService#jobInstance(String, Long)} 在当前认证租户下复核实例存在且归属匹配。
 *   <li>统一不可用反馈：跨租户、对象不存在与无权限统一返回 {@link DiagnosisAuthorizationDecision#deny()}，不泄露存在性。
 * </ol>
 */
public final class DefaultDiagnosisAuthorizationPort implements DiagnosisAuthorizationPort {

    private static final String ROLE_OPERATOR = "ROLE_OPERATOR";
    private static final Set<DiagnosisScenario> JOB_INSTANCE_SCENARIOS =
            EnumSet.of(DiagnosisScenario.JOB_FAILED, DiagnosisScenario.JOB_STUCK);
    private static final Set<String> BASIC_INSTANCE_READ_ROLES = Set.of(
            ConsoleRoles.ADMIN,
            ConsoleRoles.AUDITOR,
            ConsoleRoles.TENANT_ADMIN,
            ConsoleRoles.TENANT_USER,
            ROLE_OPERATOR);

    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    public DefaultDiagnosisAuthorizationPort(ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider) {
        this.queryServiceProvider = queryServiceProvider;
    }

    @Override
    public DiagnosisAuthorizationDecision authorize(DiagnosisRequest request) {
        if (!isRequestEligible(request)) {
            return DiagnosisAuthorizationDecision.deny();
        }
        Set<String> allowedFieldScopes = resolveAllowedFieldScopes(request.actorRoles());
        if (EmptyValues.isEmpty(allowedFieldScopes)) {
            return DiagnosisAuthorizationDecision.deny();
        }
        if (!isTargetVisibleInTenant(request)) {
            return DiagnosisAuthorizationDecision.deny();
        }
        return DiagnosisAuthorizationDecision.allow(allowedFieldScopes);
    }

    private static boolean isRequestEligible(DiagnosisRequest request) {
        if (request == null) {
            return false;
        }
        if (EmptyValues.isBlank(request.tenantId()) || EmptyValues.isBlank(request.actorUserId())) {
            return false;
        }
        if (request.targetId() <= 0L) {
            return false;
        }
        if (request.targetType() == DiagnosisTargetType.JOB_INSTANCE) {
            return JOB_INSTANCE_SCENARIOS.contains(request.scenario());
        }
        if (request.targetType() == DiagnosisTargetType.WORKFLOW_RUN) {
            return request.scenario() == DiagnosisScenario.WORKFLOW_RUN;
        }
        if (request.targetType() == DiagnosisTargetType.DEAD_LETTER) {
            return request.scenario() == DiagnosisScenario.DEAD_LETTER;
        }
        if (request.targetType() == DiagnosisTargetType.FILE_RECORD) {
            return request.scenario() == DiagnosisScenario.FILE_PIPELINE;
        }
        return false;
    }

    private static Set<String> resolveAllowedFieldScopes(Set<String> actorRoles) {
        if (EmptyValues.isEmpty(actorRoles)) {
            return Set.of();
        }
        boolean hasBasicReadRole = actorRoles.stream().anyMatch(BASIC_INSTANCE_READ_ROLES::contains);
        if (!hasBasicReadRole) {
            return Set.of();
        }
        Set<String> scopes = new LinkedHashSet<>();
        scopes.add(DiagnosisFieldScopes.BASIC_INSTANCE);
        if (actorRoles.contains(ConsoleRoles.ADMIN)) {
            scopes.add(DiagnosisFieldScopes.CLUSTER_DEEP);
        }
        return Set.copyOf(scopes);
    }

    private boolean isTargetVisibleInTenant(DiagnosisRequest request) {
        ConsoleQueryApplicationService queryService =
                queryServiceProvider == null ? null : queryServiceProvider.getIfAvailable();
        if (queryService == null) {
            return false;
        }
        if (request.targetType() == DiagnosisTargetType.WORKFLOW_RUN) {
            return isWorkflowRunVisibleInTenant(queryService, request.tenantId(), request.targetId());
        }
        if (request.targetType() == DiagnosisTargetType.DEAD_LETTER) {
            return isDeadLetterVisibleInTenant(queryService, request.tenantId(), request.targetId());
        }
        if (request.targetType() == DiagnosisTargetType.FILE_RECORD) {
            return isFileRecordVisibleInTenant(queryService, request.tenantId(), request.targetId());
        }
        return isJobInstanceVisibleInTenant(queryService, request.tenantId(), request.targetId());
    }

    private static boolean isDeadLetterVisibleInTenant(
            ConsoleQueryApplicationService queryService, String tenantId, long targetId) {
        DeadLetterQueryRequest query = new DeadLetterQueryRequest();
        query.setTenantId(tenantId);
        query.setPageNo(1);
        query.setPageSize(200);
        PageResponse<ConsoleDeadLetterTaskResponse> page;
        try {
            page = queryService.deadLetters(query);
        } catch (BizException ex) {
            return false;
        }
        if (page == null || EmptyValues.isEmpty(page.items())) {
            return false;
        }
        return page.items().stream()
                .anyMatch(item ->
                        item != null && Long.valueOf(targetId).equals(item.id()) && tenantId.equals(item.tenantId()));
    }

    private static boolean isFileRecordVisibleInTenant(
            ConsoleQueryApplicationService queryService, String tenantId, long targetId) {
        ConsoleFileRecordDetailResponse detail;
        try {
            detail = queryService.fileRecordDetail(tenantId, targetId);
        } catch (BizException ex) {
            return false;
        }
        return detail != null && tenantId.equals(detail.tenantId());
    }

    private static boolean isJobInstanceVisibleInTenant(
            ConsoleQueryApplicationService queryService, String tenantId, long targetId) {
        ConsoleJobInstanceResponse instance;
        try {
            instance = queryService.jobInstance(tenantId, targetId);
        } catch (BizException ex) {
            return false;
        }
        return instance != null && tenantId.equals(instance.tenantId());
    }

    private static boolean isWorkflowRunVisibleInTenant(
            ConsoleQueryApplicationService queryService, String tenantId, long targetId) {
        ConsoleWorkflowRunResponse workflowRun;
        try {
            workflowRun = queryService.workflowRun(tenantId, targetId);
        } catch (BizException ex) {
            return false;
        }
        return workflowRun != null && tenantId.equals(workflowRun.tenantId());
    }
}
