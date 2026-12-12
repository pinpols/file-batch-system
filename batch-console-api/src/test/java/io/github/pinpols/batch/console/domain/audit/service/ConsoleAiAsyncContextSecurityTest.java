package io.github.pinpols.batch.console.domain.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.diagnosis.DefaultDiagnosisAuthorizationPort;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisAuthorizationDecision;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisFieldScopes;
import io.github.pinpols.batch.console.application.audit.diagnosis.DiagnosisRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

/** AI-SEC-08 安全回归：验证异步线程上下文缺失 fail-closed、撤权即时生效以及并发双租户线程隔离。 */
@DisplayName("AI-SEC-08 异步安全上下文 fail-closed 与并发/撤权隔离回归")
class ConsoleAiAsyncContextSecurityTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-13T08:00:00Z");

    @AfterEach
    void clearMainThreadSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("主线程已认证但异步线程未传播安全上下文时必须 fail-closed 拒绝")
    void shouldFailClosedInAsyncThread_whenSecurityContextIsNotPropagated() throws Exception {
        ConsoleAiAuthorizationService service = newAuthorizationService(List.of("admin"), List.of(ConsoleRoles.ADMIN));
        UsernamePasswordAuthenticationToken mainAuth = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority(ConsoleRoles.ADMIN)));
        SecurityContextHolder.getContext().setAuthentication(mainAuth);
        assertThatCode(service::assertAllowed).doesNotThrowAnyException();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CompletableFuture<AsyncAuthCheckResult> future = CompletableFuture.supplyAsync(
                    () -> {
                        ResultCode errorCode = captureForbiddenCode(service);
                        boolean imageAllowed = service.isImageUploadAllowed();
                        return new AsyncAuthCheckResult(errorCode, imageAllowed);
                    },
                    executor);
            AsyncAuthCheckResult result = future.get(5, TimeUnit.SECONDS);

            assertThat(result.errorCode()).isEqualTo(ResultCode.FORBIDDEN);
            assertThat(result.imageUploadAllowed()).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("异步线程中未认证令牌、匿名主体与空白 principal 均必须 fail-closed 拒绝")
    void shouldFailClosedInAsyncThread_whenAuthenticationIsUnauthenticatedAnonymousOrBlankPrincipal() throws Exception {
        ConsoleAiAuthorizationService service = newAuthorizationService(List.of("admin"), List.of(ConsoleRoles.ADMIN));
        List<Authentication> invalidAuthentications = List.of(
                UsernamePasswordAuthenticationToken.unauthenticated("admin", null),
                new AnonymousAuthenticationToken(
                        "anon-key", "anonymousUser", List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))),
                new UsernamePasswordAuthenticationToken(
                        "   ", null, List.of(new SimpleGrantedAuthority(ConsoleRoles.ADMIN))));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            for (Authentication candidate : invalidAuthentications) {
                CompletableFuture<AsyncAuthCheckResult> future = CompletableFuture.supplyAsync(
                        () -> {
                            SecurityContextHolder.getContext().setAuthentication(candidate);
                            try {
                                ResultCode errorCode = captureForbiddenCode(service);
                                boolean imageAllowed = service.isImageUploadAllowed();
                                return new AsyncAuthCheckResult(errorCode, imageAllowed);
                            } finally {
                                SecurityContextHolder.clearContext();
                            }
                        },
                        executor);
                AsyncAuthCheckResult result = future.get(5, TimeUnit.SECONDS);

                assertThat(result.errorCode()).isEqualTo(ResultCode.FORBIDDEN);
                assertThat(result.imageUploadAllowed()).isFalse();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("用户或角色从白名单撤权后，异步线程后续校验立即 fail-closed 拒绝")
    void shouldFailClosedInAsyncThread_whenUserOrAuthorityRevokedFromWhitelist() throws Exception {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedUsers(List.of("alice"));
        properties.setAllowedAuthorities(List.of("ROLE_OPERATOR"));
        ConsoleAiAuthorizationService service = new ConsoleAiAuthorizationService(properties);
        UsernamePasswordAuthenticationToken aliceAuth = new UsernamePasswordAuthenticationToken(
                "alice", null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Boolean allowedBeforeRevoke = CompletableFuture.supplyAsync(
                            () -> {
                                SecurityContextHolder.getContext().setAuthentication(aliceAuth);
                                try {
                                    service.assertAllowed();
                                    return service.isImageUploadAllowed();
                                } finally {
                                    SecurityContextHolder.clearContext();
                                }
                            },
                            executor)
                    .get(5, TimeUnit.SECONDS);
            assertThat(allowedBeforeRevoke).isTrue();

            properties.setAllowedUsers(List.of("admin"));
            properties.setAllowedAuthorities(List.of(ConsoleRoles.ADMIN));

            AsyncAuthCheckResult resultAfterRevoke = CompletableFuture.supplyAsync(
                            () -> {
                                SecurityContextHolder.getContext().setAuthentication(aliceAuth);
                                try {
                                    ResultCode errorCode = captureForbiddenCode(service);
                                    boolean imageAllowed = service.isImageUploadAllowed();
                                    return new AsyncAuthCheckResult(errorCode, imageAllowed);
                                } finally {
                                    SecurityContextHolder.clearContext();
                                }
                            },
                            executor)
                    .get(5, TimeUnit.SECONDS);

            assertThat(resultAfterRevoke.errorCode()).isEqualTo(ResultCode.FORBIDDEN);
            assertThat(resultAfterRevoke.imageUploadAllowed()).isFalse();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("异步线程缺失安全上下文或跨租户调用诊断授权端口时统一 fail-closed 拒绝")
    void shouldDenyDiagnosisInAsyncThread_whenSecurityContextMissingOrCrossTenant() throws Exception {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-alpha", 202L)).thenReturn(instanceOf("tenant-beta", 202L));
        DefaultDiagnosisAuthorizationPort port = new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            DiagnosisAuthorizationDecision missingContextDecision = CompletableFuture.supplyAsync(
                            () -> {
                                Authentication auth =
                                        SecurityContextHolder.getContext().getAuthentication();
                                String actorUserId =
                                        auth == null || EmptyValues.isBlank(auth.getName()) ? "" : auth.getName();
                                Set<String> roles = extractRoles(auth);
                                DiagnosisRequest request = new DiagnosisRequest(
                                        "tenant-alpha",
                                        actorUserId,
                                        roles,
                                        DiagnosisScenario.JOB_FAILED,
                                        DiagnosisTargetType.JOB_INSTANCE,
                                        101L,
                                        FIXED_TIME);
                                return port.authorize(request);
                            },
                            executor)
                    .get(5, TimeUnit.SECONDS);

            assertThat(missingContextDecision.allowed()).isFalse();
            assertThat(missingContextDecision.allowedFieldScopes()).isEmpty();
            verifyNoInteractions(queryService);

            DiagnosisAuthorizationDecision crossTenantDecision = CompletableFuture.supplyAsync(
                            () -> {
                                DiagnosisRequest request = new DiagnosisRequest(
                                        "tenant-alpha",
                                        "admin-alpha",
                                        Set.of(ConsoleRoles.ADMIN),
                                        DiagnosisScenario.JOB_STUCK,
                                        DiagnosisTargetType.JOB_INSTANCE,
                                        202L,
                                        FIXED_TIME);
                                return port.authorize(request);
                            },
                            executor)
                    .get(5, TimeUnit.SECONDS);

            assertThat(crossTenantDecision.allowed()).isFalse();
            assertThat(crossTenantDecision.denialCode()).isEqualTo(DiagnosisAuthorizationDecision.DENY_UNAVAILABLE);
            assertThat(crossTenantDecision.allowedFieldScopes()).isEmpty();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("并发双租户线程交替请求时 SecurityContextHolder 严格隔离，不串租户且不串 ADMIN 与 AUDITOR 角色")
    void shouldIsolateConcurrentDualTenantThreads_whenAdminAndAuditorInterleave() throws Exception {
        ConsoleAiAuthorizationService authorizationService =
                newAuthorizationService(List.of(), List.of(ConsoleRoles.ADMIN, ConsoleRoles.AUDITOR));
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-alpha", 101L)).thenReturn(instanceOf("tenant-alpha", 101L));
        when(queryService.jobInstance("tenant-beta", 202L)).thenReturn(instanceOf("tenant-beta", 202L));
        when(queryService.jobInstance("tenant-alpha", 202L)).thenReturn(instanceOf("tenant-beta", 202L));
        when(queryService.jobInstance("tenant-beta", 101L)).thenReturn(instanceOf("tenant-alpha", 101L));
        DefaultDiagnosisAuthorizationPort diagnosisPort =
                new DefaultDiagnosisAuthorizationPort(providerOf(queryService));

        int rounds = 12;
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        TenantIsolationSpec alphaSpec = new TenantIsolationSpec(
                "tenant-alpha",
                "admin-alpha",
                ConsoleRoles.ADMIN,
                101L,
                202L,
                true,
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE, DiagnosisFieldScopes.CLUSTER_DEEP));
        TenantIsolationSpec betaSpec = new TenantIsolationSpec(
                "tenant-beta",
                "auditor-beta",
                ConsoleRoles.AUDITOR,
                202L,
                101L,
                false,
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        try {
            CompletableFuture<Void> alphaTask = CompletableFuture.runAsync(
                    () -> runTenantIsolationLoop(barrier, rounds, alphaSpec, authorizationService, diagnosisPort),
                    executor);
            CompletableFuture<Void> betaTask = CompletableFuture.runAsync(
                    () -> runTenantIsolationLoop(barrier, rounds, betaSpec, authorizationService, diagnosisPort),
                    executor);

            CompletableFuture.allOf(alphaTask, betaTask).get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    private static void runTenantIsolationLoop(
            CyclicBarrier barrier,
            int rounds,
            TenantIsolationSpec spec,
            ConsoleAiAuthorizationService authorizationService,
            DefaultDiagnosisAuthorizationPort diagnosisPort) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken(
                spec.username(), null, List.of(new SimpleGrantedAuthority(spec.role())));
        for (int round = 0; round < rounds; round++) {
            SecurityContextHolder.getContext().setAuthentication(token);
            try {
                barrier.await(5, TimeUnit.SECONDS);
                Authentication currentAuth = SecurityContextHolder.getContext().getAuthentication();
                assertThat(currentAuth).isNotNull();
                assertThat(currentAuth.getName()).isEqualTo(spec.username());

                authorizationService.assertAllowed();
                assertThat(authorizationService.isImageUploadAllowed()).isEqualTo(spec.expectedImageUploadAllowed());

                Set<String> currentRoles = extractRoles(currentAuth);
                DiagnosisRequest ownedRequest = new DiagnosisRequest(
                        spec.tenantId(),
                        currentAuth.getName(),
                        currentRoles,
                        DiagnosisScenario.JOB_FAILED,
                        DiagnosisTargetType.JOB_INSTANCE,
                        spec.ownedTargetId(),
                        FIXED_TIME);
                DiagnosisAuthorizationDecision ownedDecision = diagnosisPort.authorize(ownedRequest);
                assertThat(ownedDecision.allowed()).isTrue();
                assertThat(ownedDecision.allowedFieldScopes())
                        .containsExactlyInAnyOrderElementsOf(spec.expectedScopes());

                DiagnosisRequest foreignRequest = new DiagnosisRequest(
                        spec.tenantId(),
                        currentAuth.getName(),
                        currentRoles,
                        DiagnosisScenario.JOB_FAILED,
                        DiagnosisTargetType.JOB_INSTANCE,
                        spec.foreignTargetId(),
                        FIXED_TIME);
                DiagnosisAuthorizationDecision foreignDecision = diagnosisPort.authorize(foreignRequest);
                assertThat(foreignDecision.allowed()).isFalse();
                barrier.await(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("Concurrent isolation check failed for " + spec.username(), ex);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    private static ResultCode captureForbiddenCode(ConsoleAiAuthorizationService service) {
        try {
            service.assertAllowed();
            return null;
        } catch (BizException ex) {
            return ex.getCode();
        }
    }

    private static Set<String> extractRoles(Authentication authentication) {
        if (authentication == null || EmptyValues.isEmpty(authentication.getAuthorities())) {
            return Set.of();
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(EmptyValues::hasText)
                .collect(Collectors.toSet());
    }

    private static ConsoleAiAuthorizationService newAuthorizationService(
            List<String> allowedUsers, List<String> allowedAuthorities) {
        ConsoleAiProperties properties = new ConsoleAiProperties();
        properties.setEnabled(true);
        properties.setAllowedUsers(allowedUsers);
        properties.setAllowedAuthorities(allowedAuthorities);
        return new ConsoleAiAuthorizationService(properties);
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

    private record AsyncAuthCheckResult(ResultCode errorCode, boolean imageUploadAllowed) {}

    private record TenantIsolationSpec(
            String tenantId,
            String username,
            String role,
            long ownedTargetId,
            long foreignTargetId,
            boolean expectedImageUploadAllowed,
            Set<String> expectedScopes) {}
}
