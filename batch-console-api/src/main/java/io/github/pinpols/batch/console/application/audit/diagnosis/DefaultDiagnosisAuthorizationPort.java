package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.config.ConsoleConfigApplicationService;
import io.github.pinpols.batch.console.application.contract.response.config.ConsoleConfigReleaseResponse;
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

    private static final DateTimeFormatter BIZ_DATE_ID_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;
    private static final Set<String> CONFIG_READ_ROLES =
            Set.of(ConsoleRoles.ADMIN, ConsoleRoles.TENANT_ADMIN, ConsoleRoles.AUDITOR);

    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;
    private final ObjectProvider<ConsoleConfigApplicationService> configServiceProvider;

    public DefaultDiagnosisAuthorizationPort(ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider) {
        this(queryServiceProvider, null);
    }

    public DefaultDiagnosisAuthorizationPort(
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider,
            ObjectProvider<ConsoleConfigApplicationService> configServiceProvider) {
        this.queryServiceProvider = queryServiceProvider;
        this.configServiceProvider = configServiceProvider;
    }

    @Override
    public DiagnosisAuthorizationDecision authorize(DiagnosisRequest request) {
        if (!isRequestEligible(request)) {
            return DiagnosisAuthorizationDecision.deny();
        }
        Set<String> allowedFieldScopes = resolveAllowedFieldScopes(request.targetType(), request.actorRoles());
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
        if (request.targetType() == DiagnosisTargetType.CONFIG_RELEASE) {
            if (request.scenario() != DiagnosisScenario.CONFIG_RELEASE_DIFF) {
                return false;
            }
            Long compareId = request.secondaryTargetId();
            return compareId == null || compareId > 0L;
        }
        if (request.targetType() == DiagnosisTargetType.DAILY_REPORT) {
            return request.scenario() == DiagnosisScenario.DAILY_HANDOVER && isValidBizDateId(request.targetId());
        }
        return false;
    }

    private static boolean isValidBizDateId(long targetId) {
        String digits = String.valueOf(targetId);
        if (digits.length() != 8) {
            return false;
        }
        try {
            LocalDate.parse(digits, BIZ_DATE_ID_FORMATTER);
            return true;
        } catch (DateTimeParseException ex) {
            return false;
        }
    }

    private static Set<String> resolveAllowedFieldScopes(DiagnosisTargetType targetType, Set<String> actorRoles) {
        if (EmptyValues.isEmpty(actorRoles)) {
            return Set.of();
        }
        if (targetType == DiagnosisTargetType.CONFIG_RELEASE) {
            boolean hasConfigReadRole = actorRoles.stream().anyMatch(CONFIG_READ_ROLES::contains);
            if (!hasConfigReadRole) {
                return Set.of();
            }
            return Set.of(DiagnosisFieldScopes.BASIC_INSTANCE);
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
        if (request.targetType() == DiagnosisTargetType.DAILY_REPORT) {
            return true;
        }
        if (request.targetType() == DiagnosisTargetType.CONFIG_RELEASE) {
            return isConfigReleaseVisibleInTenant(request);
        }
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

    private boolean isConfigReleaseVisibleInTenant(DiagnosisRequest request) {
        ConsoleConfigApplicationService configService =
                configServiceProvider == null ? null : configServiceProvider.getIfAvailable();
        if (configService == null) {
            return false;
        }
        if (!isSingleConfigReleaseVisible(configService, request.tenantId(), request.targetId())) {
            return false;
        }
        Long compareReleaseId = request.secondaryTargetId();
        if (compareReleaseId != null) {
            return isSingleConfigReleaseVisible(configService, request.tenantId(), compareReleaseId);
        }
        return true;
    }

    private static boolean isSingleConfigReleaseVisible(
            ConsoleConfigApplicationService configService, String tenantId, long releaseId) {
        ConsoleConfigReleaseResponse detail;
        try {
            detail = configService.configReleaseDetail(tenantId, releaseId);
        } catch (BizException ex) {
            return false;
        }
        return detail != null && tenantId.equals(detail.tenantId());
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
