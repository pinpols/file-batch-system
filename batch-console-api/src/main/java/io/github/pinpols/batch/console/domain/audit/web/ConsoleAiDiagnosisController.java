package io.github.pinpols.batch.console.domain.audit.web;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisHarnessResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.validation.constraints.Positive;

/**
 * Console AI 诊断 Harness 只读入口。
 *
 * <p>独立于 AI 总开关与聊天白名单运行：有作业实例只读权限的业务用户即可获取结构化事实卡与确定性规则发现；排序外发由门控 fail-closed 保护。
 */
@RestController
@Validated
@RequestMapping("/api/console/ops/job-instances")
@PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
@RequiredArgsConstructor
public class ConsoleAiDiagnosisController {

    private final ConsoleAiDiagnosisOrchestrator orchestrator;
    private final TenantIdResolver tenantIdResolver;
    private final ConsoleResponseFactory responseFactory;
    private final ObjectProvider<Clock> clockProvider;

    @GetMapping("/{instanceId}/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseJobInstance(
            @PathVariable("instanceId") @Positive long instanceId,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "scenario", required = false) DiagnosisScenario scenario,
            @RequestParam(value = "rankingRequested", defaultValue = "false") boolean rankingRequested) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            DiagnosisOutcome unavailableOutcome =
                    DiagnosisOutcome.unavailable(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
            ConsoleAiDiagnosisHarnessResponse unavailableResponse =
                    ConsoleAiDiagnosisHarnessResponse.fromOutcome(unavailableOutcome);
            return responseFactory.success(unavailableResponse);
        }
        String resolvedTenantId = tenantIdResolver.resolveTenant(tenantId);
        DiagnosisScenario resolvedScenario = scenario == null ? DiagnosisScenario.JOB_FAILED : scenario;
        Clock effectiveClock = clockProvider.getIfAvailable(Clock::systemUTC);
        DiagnosisRequest request = new DiagnosisRequest(
                resolvedTenantId,
                actor.userId(),
                actor.roles(),
                resolvedScenario,
                DiagnosisTargetType.JOB_INSTANCE,
                instanceId,
                Instant.now(effectiveClock));
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(request, rankingRequested);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    private static ActorContext resolveActorContext() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        String userId;
        Set<String> roles;
        if (authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            userId = principal.username();
            roles = EmptyValues.isNotEmpty(principal.authorities())
                    ? Set.copyOf(principal.authorities())
                    : extractAuthorities(authentication.getAuthorities());
        } else {
            userId = authentication.getName();
            roles = extractAuthorities(authentication.getAuthorities());
        }
        if (EmptyValues.isBlank(userId)) {
            return null;
        }
        return new ActorContext(userId, roles);
    }

    private static Set<String> extractAuthorities(Collection<? extends GrantedAuthority> authorities) {
        if (EmptyValues.isEmpty(authorities)) {
            return Set.of();
        }
        return authorities.stream()
                .map(GrantedAuthority::getAuthority)
                .filter(EmptyValues::hasText)
                .collect(Collectors.toUnmodifiableSet());
    }

    private record ActorContext(String userId, Set<String> roles) {}
}
