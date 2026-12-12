package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

@DisplayName("诊断授权端口测试: 角色权限矩阵、双租户隔离不泄露存在性与场景白名单")
class DefaultDiagnosisAuthorizationPortTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

    @Test
    @DisplayName("ROLE_ADMIN 访问本租户作业实例时同时获授基础与集群深度诊断范围")
    void shouldGrantBasicAndClusterDeepScopes_whenRoleIsAdmin() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-a", 101L)).thenReturn(instanceOf("tenant-a", 101L));
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        DiagnosisAuthorizationDecision decision = port.authorize(request(
                "tenant-a",
                "admin-1",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_STUCK,
                DiagnosisTargetType.JOB_INSTANCE,
                101L));

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.denialCode()).isNull();
        assertThat(decision.allowedFieldScopes())
                .containsExactlyInAnyOrder(DiagnosisFieldScopes.BASIC_INSTANCE, DiagnosisFieldScopes.CLUSTER_DEEP);
    }

    @Test
    @DisplayName("ROLE_AUDITOR 与租户业务角色仅获授基础事实范围, 禁止读取管理员集群深度诊断")
    void shouldGrantOnlyBasicScope_whenRoleIsAuditorOrTenantRole() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-a", 101L)).thenReturn(instanceOf("tenant-a", 101L));
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        for (String role :
                Set.of(ConsoleRoles.AUDITOR, ConsoleRoles.TENANT_ADMIN, ConsoleRoles.TENANT_USER, "ROLE_OPERATOR")) {
            DiagnosisAuthorizationDecision decision = port.authorize(request(
                    "tenant-a",
                    "user-" + role,
                    Set.of(role),
                    DiagnosisScenario.JOB_FAILED,
                    DiagnosisTargetType.JOB_INSTANCE,
                    101L));

            assertThat(decision.allowed()).as("role=%s", role).isTrue();
            assertThat(decision.allowedFieldScopes())
                    .as("role=%s must not receive CLUSTER_DEEP", role)
                    .containsExactly(DiagnosisFieldScopes.BASIC_INSTANCE);
        }
    }

    @Test
    @DisplayName("无业务读权限角色或仅 AI 白名单角色一律拒绝, 且不查询业务对象")
    void shouldDenyWithoutQuery_whenActorLacksBusinessReadRole() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        DiagnosisAuthorizationDecision aiOnlyDecision = port.authorize(request(
                "tenant-a",
                "ai-only-user",
                Set.of("ROLE_AI_ONLY"),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                101L));
        DiagnosisAuthorizationDecision emptyRoleDecision = port.authorize(request(
                "tenant-a",
                "guest-user",
                Set.of(),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                101L));

        assertThat(aiOnlyDecision.allowed()).isFalse();
        assertThat(aiOnlyDecision.denialCode()).isEqualTo(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
        assertThat(aiOnlyDecision.allowedFieldScopes()).isEmpty();
        assertThat(emptyRoleDecision.allowed()).isFalse();
        assertThat(emptyRoleDecision.denialCode()).isEqualTo(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
        verifyNoInteractions(queryService);
    }

    @Test
    @DisplayName("双租户跨租户访问、对象不存在与租户校验失败返回完全一致的不可用决策, 不泄露存在性")
    void shouldReturnIdenticalUnavailableDecision_whenCrossTenantOrMissingTarget() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-a", 201L)).thenReturn(instanceOf("tenant-b", 201L));
        when(queryService.jobInstance("tenant-a", 202L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "error.job_instance.not_found"));
        when(queryService.jobInstance("tenant-a", 203L))
                .thenThrow(BizException.of(ResultCode.FORBIDDEN, "error.tenant.mismatch"));
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        DiagnosisAuthorizationDecision wrongTenantPayload = port.authorize(request(
                "tenant-a",
                "admin-a",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                201L));
        DiagnosisAuthorizationDecision notFoundTarget = port.authorize(request(
                "tenant-a",
                "admin-a",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                202L));
        DiagnosisAuthorizationDecision forbiddenTarget = port.authorize(request(
                "tenant-a",
                "admin-a",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.JOB_INSTANCE,
                203L));

        assertThat(wrongTenantPayload).isEqualTo(DiagnosisAuthorizationDecision.deny());
        assertThat(notFoundTarget).isEqualTo(DiagnosisAuthorizationDecision.deny());
        assertThat(forbiddenTarget).isEqualTo(DiagnosisAuthorizationDecision.deny());
    }

    @Test
    @DisplayName("未开放的 WORKFLOW_RUN 场景与非 JOB_INSTANCE 对象类型一律拒绝")
    void shouldDenyUnsupportedScenarioAndTargetType() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        DiagnosisAuthorizationDecision workflowScenario = port.authorize(request(
                "tenant-a",
                "admin-1",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.WORKFLOW_RUN,
                DiagnosisTargetType.JOB_INSTANCE,
                101L));
        DiagnosisAuthorizationDecision workflowTarget = port.authorize(request(
                "tenant-a",
                "admin-1",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.JOB_FAILED,
                DiagnosisTargetType.WORKFLOW_RUN,
                101L));

        assertThat(workflowScenario).isEqualTo(DiagnosisAuthorizationDecision.deny());
        assertThat(workflowTarget).isEqualTo(DiagnosisAuthorizationDecision.deny());
        verifyNoInteractions(queryService);
    }

    private static DiagnosisRequest request(
            String tenantId,
            String userId,
            Set<String> roles,
            DiagnosisScenario scenario,
            DiagnosisTargetType targetType,
            long targetId) {
        return new DiagnosisRequest(tenantId, userId, roles, scenario, targetType, targetId, NOW);
    }

    private static ConsoleJobInstanceResponse instanceOf(String tenantId, long id) {
        return ConsoleJobInstanceResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .jobCode("SETTLE_DAILY")
                .instanceStatus("FAILED")
                .build();
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ConsoleQueryApplicationService> providerOf(
            ConsoleQueryApplicationService queryService) {
        ObjectProvider<ConsoleQueryApplicationService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(queryService);
        return provider;
    }
}
