package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;

/**
 * 服务端诊断编排入参。
 *
 * <p>调用入口只能提供对象引用与场景枚举；认证租户、主体身份与角色均由服务端上下文注入，禁止由模型或客户端历史扩展。
 */
public record DiagnosisRequest(
        String tenantId,
        String actorUserId,
        Set<String> actorRoles,
        DiagnosisScenario scenario,
        DiagnosisTargetType targetType,
        long targetId,
        Instant requestTime,
        Long secondaryTargetId) {

    public DiagnosisRequest(
            String tenantId,
            String actorUserId,
            Set<String> actorRoles,
            DiagnosisScenario scenario,
            DiagnosisTargetType targetType,
            long targetId,
            Instant requestTime) {
        this(tenantId, actorUserId, actorRoles, scenario, targetType, targetId, requestTime, null);
    }

    public DiagnosisRequest {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(actorUserId, "actorUserId must not be null");
        Objects.requireNonNull(scenario, "scenario must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        Objects.requireNonNull(requestTime, "requestTime must not be null");
        actorRoles = actorRoles == null ? Set.of() : Set.copyOf(actorRoles);
    }
}
