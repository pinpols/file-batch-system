package io.github.pinpols.batch.console.domain.audit.web;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisOrchestrator;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.domain.audit.application.ConsoleAiDiagnosisGovernanceUseCase;
import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisHarnessResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.Idempotent;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

/**
 * Console AI 诊断 Harness 入口。
 *
 * <p>独立于 AI 总开关与聊天白名单运行：有作业实例只读权限的业务用户即可获取结构化事实卡与确定性规则发现；排序外发由门控 fail-closed 保护。
 *
 * <p>{@code GET} 仅返回事实卡，保证零外部模型调用、零计费预留与零业务状态变更；可能触发模型外发与预算预占的排序固定走 CSRF 双提交保护的 {@code POST}
 * 子路径，避免浏览器跨站 GET 导航（SameSite=Lax 仍会携带 HttpOnly 会话 Cookie）消耗租户预算。
 */
@RestController
@Validated
@RequestMapping("/api/console/ops")
@PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
public class ConsoleAiDiagnosisController {

    private static final DateTimeFormatter BIZ_DATE_ID_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private final ConsoleAiDiagnosisOrchestrator orchestrator;
    private final TenantIdResolver tenantIdResolver;
    private final ConsoleResponseFactory responseFactory;
    private final ObjectProvider<Clock> clockProvider;
    private final ObjectProvider<ConsoleAiDiagnosisGovernanceUseCase> governanceServiceProvider;
    private final ObjectProvider<BatchTimezoneProvider> timezoneProvider;

    public ConsoleAiDiagnosisController(
            ConsoleAiDiagnosisOrchestrator orchestrator,
            TenantIdResolver tenantIdResolver,
            ConsoleResponseFactory responseFactory,
            ObjectProvider<Clock> clockProvider) {
        this(orchestrator, tenantIdResolver, responseFactory, clockProvider, null, null);
    }

    public ConsoleAiDiagnosisController(
            ConsoleAiDiagnosisOrchestrator orchestrator,
            TenantIdResolver tenantIdResolver,
            ConsoleResponseFactory responseFactory,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisGovernanceUseCase> governanceServiceProvider) {
        this(orchestrator, tenantIdResolver, responseFactory, clockProvider, governanceServiceProvider, null);
    }

    @Autowired
    public ConsoleAiDiagnosisController(
            ConsoleAiDiagnosisOrchestrator orchestrator,
            TenantIdResolver tenantIdResolver,
            ConsoleResponseFactory responseFactory,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<ConsoleAiDiagnosisGovernanceUseCase> governanceServiceProvider,
            ObjectProvider<BatchTimezoneProvider> timezoneProvider) {
        this.orchestrator = orchestrator;
        this.tenantIdResolver = tenantIdResolver;
        this.responseFactory = responseFactory;
        this.clockProvider = clockProvider;
        this.governanceServiceProvider = governanceServiceProvider;
        this.timezoneProvider = timezoneProvider;
    }

    @GetMapping("/job-instances/{instanceId}/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseJobInstance(
            @PathVariable("instanceId") @Positive long instanceId,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "scenario", required = false) DiagnosisScenario scenario) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(
                buildRequest(actor, DiagnosisTargetType.JOB_INSTANCE, instanceId, tenantId, scenario));
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/job-instances/{instanceId}/diagnosis-harness/ranking")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankJobInstanceDiagnosis(
            @PathVariable("instanceId") @Positive long instanceId,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "scenario", required = false) DiagnosisScenario scenario) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(
                buildRequest(actor, DiagnosisTargetType.JOB_INSTANCE, instanceId, tenantId, scenario), true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @GetMapping("/workflow-runs/{workflowRunId}/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseWorkflowRun(
            @PathVariable("workflowRunId") @Positive long workflowRunId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(buildRequest(
                actor, DiagnosisTargetType.WORKFLOW_RUN, workflowRunId, tenantId, DiagnosisScenario.WORKFLOW_RUN));
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/workflow-runs/{workflowRunId}/diagnosis-harness/ranking")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankWorkflowRunDiagnosis(
            @PathVariable("workflowRunId") @Positive long workflowRunId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(
                buildRequest(
                        actor,
                        DiagnosisTargetType.WORKFLOW_RUN,
                        workflowRunId,
                        tenantId,
                        DiagnosisScenario.WORKFLOW_RUN),
                true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @GetMapping("/dead-letters/{deadLetterId}/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseDeadLetter(
            @PathVariable("deadLetterId") @Positive long deadLetterId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(buildRequest(
                actor, DiagnosisTargetType.DEAD_LETTER, deadLetterId, tenantId, DiagnosisScenario.DEAD_LETTER));
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/dead-letters/{deadLetterId}/diagnosis-harness/ranking")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankDeadLetterDiagnosis(
            @PathVariable("deadLetterId") @Positive long deadLetterId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(
                buildRequest(
                        actor, DiagnosisTargetType.DEAD_LETTER, deadLetterId, tenantId, DiagnosisScenario.DEAD_LETTER),
                true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @GetMapping("/files/{fileId}/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseFileRecord(
            @PathVariable("fileId") @Positive long fileId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(buildRequest(
                actor, DiagnosisTargetType.FILE_RECORD, fileId, tenantId, DiagnosisScenario.FILE_PIPELINE));
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/files/{fileId}/diagnosis-harness/ranking")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankFileRecordDiagnosis(
            @PathVariable("fileId") @Positive long fileId,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(
                buildRequest(actor, DiagnosisTargetType.FILE_RECORD, fileId, tenantId, DiagnosisScenario.FILE_PIPELINE),
                true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @GetMapping("/config-releases/{releaseId}/diagnosis-harness")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseConfigRelease(
            @PathVariable("releaseId") @Positive long releaseId,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "compareReleaseId", required = false) @Positive Long compareReleaseId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisRequest request = buildRequest(
                actor,
                DiagnosisTargetType.CONFIG_RELEASE,
                releaseId,
                tenantId,
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                compareReleaseId);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(request);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/config-releases/{releaseId}/diagnosis-harness/ranking")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankConfigReleaseDiagnosis(
            @PathVariable("releaseId") @Positive long releaseId,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "compareReleaseId", required = false) @Positive Long compareReleaseId) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        DiagnosisRequest request = buildRequest(
                actor,
                DiagnosisTargetType.CONFIG_RELEASE,
                releaseId,
                tenantId,
                DiagnosisScenario.CONFIG_RELEASE_DIFF,
                compareReleaseId);
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(request, true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @GetMapping("/daily-handover/diagnosis-harness")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> diagnoseDailyHandover(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "bizDate", required = false) String bizDate) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        long bizDateId = resolveBizDateTargetId(bizDate);
        DiagnosisRequest request = buildRequest(
                actor, DiagnosisTargetType.DAILY_REPORT, bizDateId, tenantId, DiagnosisScenario.DAILY_HANDOVER, null);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(request);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/daily-handover/diagnosis-harness/ranking")
    public CommonResponse<ConsoleAiDiagnosisHarnessResponse> rankDailyHandoverDiagnosis(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "bizDate", required = false) String bizDate) {
        ActorContext actor = resolveActorContext();
        if (actor == null) {
            return unavailableResponse();
        }
        long bizDateId = resolveBizDateTargetId(bizDate);
        DiagnosisRequest request = buildRequest(
                actor, DiagnosisTargetType.DAILY_REPORT, bizDateId, tenantId, DiagnosisScenario.DAILY_HANDOVER, null);
        DiagnosisOutcome outcome = orchestrator.diagnoseWithOptionalRanking(request, true);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(outcome));
    }

    @Idempotent
    @PostMapping("/diagnosis-harness/feedback")
    public CommonResponse<ConsoleAiDiagnosisFeedbackResponse> submitDiagnosisFeedback(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @Valid @RequestBody ConsoleAiDiagnosisFeedbackRequest request) {
        ActorContext actor = resolveActorContext();
        ConsoleAiDiagnosisGovernanceUseCase governanceService =
                governanceServiceProvider == null ? null : governanceServiceProvider.getIfAvailable();
        if (actor == null || governanceService == null) {
            throw BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.common.service_unavailable");
        }
        String resolvedTenant = tenantIdResolver.resolveTenant(tenantId);
        ConsoleAiDiagnosisFeedbackResponse response =
                governanceService.recordFeedback(resolvedTenant, actor.userId(), actor.roles(), request);
        return responseFactory.success(response);
    }

    @GetMapping("/diagnosis-harness/summary")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public CommonResponse<ConsoleAiDiagnosisSummaryResponse> diagnosisSummary(
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "month", required = false) String month) {
        ConsoleAiDiagnosisGovernanceUseCase governanceService =
                governanceServiceProvider == null ? null : governanceServiceProvider.getIfAvailable();
        if (governanceService == null) {
            throw BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.common.service_unavailable");
        }
        String resolvedTenant = tenantIdResolver.resolveTenant(tenantId);
        YearMonth parsedMonth = parseOptionalMonth(month);
        ConsoleAiDiagnosisSummaryResponse response = governanceService.summarizeGovernance(resolvedTenant, parsedMonth);
        return responseFactory.success(response);
    }

    private CommonResponse<ConsoleAiDiagnosisHarnessResponse> unavailableResponse() {
        DiagnosisOutcome unavailableOutcome =
                DiagnosisOutcome.unavailable(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
        return responseFactory.success(ConsoleAiDiagnosisHarnessResponse.fromOutcome(unavailableOutcome));
    }

    private DiagnosisRequest buildRequest(
            ActorContext actor,
            DiagnosisTargetType targetType,
            long targetId,
            String tenantId,
            DiagnosisScenario scenario) {
        return buildRequest(actor, targetType, targetId, tenantId, scenario, null);
    }

    private DiagnosisRequest buildRequest(
            ActorContext actor,
            DiagnosisTargetType targetType,
            long targetId,
            String tenantId,
            DiagnosisScenario scenario,
            Long secondaryTargetId) {
        Clock effectiveClock = clockProvider.getIfAvailable(Clock::systemUTC);
        DiagnosisScenario resolvedScenario = scenario != null
                ? scenario
                : (targetType == DiagnosisTargetType.WORKFLOW_RUN
                        ? DiagnosisScenario.WORKFLOW_RUN
                        : DiagnosisScenario.JOB_FAILED);
        return new DiagnosisRequest(
                tenantIdResolver.resolveTenant(tenantId),
                actor.userId(),
                actor.roles(),
                resolvedScenario,
                targetType,
                targetId,
                Instant.now(effectiveClock),
                secondaryTargetId);
    }

    private long resolveBizDateTargetId(String bizDate) {
        Clock effectiveClock =
                clockProvider == null ? Clock.systemUTC() : clockProvider.getIfAvailable(Clock::systemUTC);
        LocalDate resolved;
        if (EmptyValues.isBlank(bizDate)) {
            resolved = effectiveClock.instant().atZone(resolveBusinessZone()).toLocalDate();
        } else {
            try {
                resolved = LocalDate.parse(bizDate.trim());
            } catch (DateTimeParseException ex) {
                throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
            }
        }
        return Long.parseLong(resolved.format(BIZ_DATE_ID_FORMATTER));
    }

    private ZoneId resolveBusinessZone() {
        BatchTimezoneProvider provider = timezoneProvider == null ? null : timezoneProvider.getIfAvailable();
        return provider != null ? provider.defaultZone() : ZoneId.of(CommonConstants.DEFAULT_TIMEZONE_ID);
    }

    private static YearMonth parseOptionalMonth(String month) {
        if (EmptyValues.isBlank(month)) {
            return null;
        }
        try {
            return YearMonth.parse(month.trim());
        } catch (DateTimeParseException ex) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.invalid_argument");
        }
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
