package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.application.contract.request.auth.AiChatRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.config.ConsoleAiClients;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiTurnStartInput;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiTurnEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiMonthlyUsageMapper;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiPromptGuard;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.shared.security.ConsoleLiveAuthorityResolver.LiveAccountAuthorities;
import io.github.pinpols.batch.console.support.ratelimit.SlidingWindowRateLimiter;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 聊天 / 流式 / 历史 / 续问 / 分享全通道安全回归矩阵（AI-SEC-10 收口）：
 * 覆盖双租户（tenant-alpha / tenant-beta）× 多角色（ADMIN / AUDITOR / 已降权原管理员 / 无权用户）
 * × 合成 L3/L4 敏感凭据（长引号密码、未闭合 PEM 私钥、邮箱、手机）零泄露与实时撤权。
 */
@DisplayName("AI 聊天与分享全通道双租户多角色安全回归矩阵 (AI-SEC-10)")
class ConsoleAiChatShareSecurityMatrixTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    private ConsoleAiProperties aiProperties;
    private AtomicReference<LiveAccountAuthorities> liveAccountState;
    private ConsoleAiAuthorizationService authorizationService;
    private ConsoleRequestMetadataResolver metadataResolver;
    private ConsoleAiPromptGuard promptGuard;
    private ConsoleAiAuditService auditService;
    private ConsoleAiConversationService conversationService;
    private ConsoleAiAttachmentService attachmentService;
    private ConsoleAiKnowledgeBase knowledgeBase;
    private ObjectProvider<ConsoleAiClients> chatClientsProvider;
    private ObjectProvider<ConsoleAiObjectContextResolver> objectContextResolverProvider;
    private DefaultConsoleAiApplicationService service;

    @BeforeEach
    void setUp() {
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        aiProperties = new ConsoleAiProperties();
        aiProperties.setEnabled(true);
        aiProperties.setAllowedUsers(List.of());
        aiProperties.setAllowedAuthorities(List.of(ConsoleRoles.ADMIN, ConsoleRoles.AUDITOR));
        aiProperties.setRateLimitPerMinute(0);
        aiProperties.setRequestTimeout(Duration.ofSeconds(5));
        aiProperties.getTools().setEnabled(false);

        liveAccountState = new AtomicReference<>();
        authorizationService = new ConsoleAiAuthorizationService(
                aiProperties, username -> Optional.ofNullable(liveAccountState.get()));

        metadataResolver = mock(ConsoleRequestMetadataResolver.class);
        promptGuard = mock(ConsoleAiPromptGuard.class);
        auditService = mock(ConsoleAiAuditService.class);
        conversationService = mock(ConsoleAiConversationService.class);
        attachmentService = mock(ConsoleAiAttachmentService.class);
        knowledgeBase = mock(ConsoleAiKnowledgeBase.class);
        chatClientsProvider = mockObjectProvider(null);
        objectContextResolverProvider = mockObjectProvider(null);
        ConsoleAiCostService costService =
                new ConsoleAiCostService(mock(ConsoleAiMonthlyUsageMapper.class), aiProperties);
        ConsoleAiMetrics metrics = new ConsoleAiMetrics(new SimpleMeterRegistry());

        StaticMessageSource messageSource = new StaticMessageSource();
        messageSource.addMessage("error.ai.refused", Locale.SIMPLIFIED_CHINESE, "已拒绝");

        service = new DefaultConsoleAiApplicationService(
                chatClientsProvider,
                aiProperties,
                metadataResolver,
                authorizationService,
                promptGuard,
                auditService,
                conversationService,
                attachmentService,
                costService,
                knowledgeBase,
                mockObjectProvider(null),
                mockObjectProvider(null),
                objectContextResolverProvider,
                mock(SlidingWindowRateLimiter.class),
                mock(BatchDateTimeSupport.class),
                metrics,
                messageSource);
    }

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("双租户跨租户分享、同租户跨角色分享（ADMIN->AUDITOR）与降权历史回放矩阵全部 fail-closed")
    void shouldEnforceCrossTenantAndCrossRoleShareAndHistoryMatrix() {
        OffsetDateTime expires = NOW.plusSeconds(3600).atOffset(ZoneOffset.UTC);

        ConsoleAiConversationService.TurnView adminTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "排查集群诊断",
                "onlineWorkers=42 password=\"SYNTHETIC_" + "X".repeat(120) + "\"",
                "COMPLETE",
                "APPROVED",
                "openai:gpt-4o",
                12,
                24,
                BigDecimal.ZERO,
                NOW,
                NOW,
                "ADMIN",
                "JOB_INSTANCE",
                "1001");
        ConsoleAiConversationService.TurnView publicTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "什么是 SLA？邮箱 ops@corp.example.com",
                "SLA 定义了作业完成时限，联系人 13812345678",
                "COMPLETE",
                "APPROVED",
                "openai:gpt-4o",
                10,
                18,
                BigDecimal.ZERO,
                NOW,
                NOW,
                "PUBLIC",
                null,
                null);
        ConsoleAiConversationService.TurnView legacyTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "旧版诊断提问",
                "旧版管理员诊断结论",
                "COMPLETE",
                "APPROVED",
                "openai:gpt-4o",
                10,
                18,
                BigDecimal.ZERO,
                NOW,
                NOW);

        when(conversationService.getSharedConversation("tenant-alpha", "tok-admin"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "tok-admin", "tenant-alpha", "集群排障", "admin-alpha", NOW, expires, List.of(adminTurn)));
        when(conversationService.getSharedConversation("tenant-alpha", "tok-public"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "tok-public", "tenant-alpha", "SLA 文档", "admin-alpha", NOW, expires, List.of(publicTurn)));
        when(conversationService.getSharedConversation("tenant-alpha", "tok-legacy"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "tok-legacy", "tenant-alpha", "旧会话", "admin-alpha", NOW, expires, List.of(legacyTurn)));

        // 1. tenant-beta 管理员尝试跨租户读取 tenant-alpha 分享 -> FORBIDDEN
        authenticate("admin-beta", "tenant-beta", ConsoleRoles.ADMIN);
        assertThatThrownBy(() -> service.sharedConversation("tenant-alpha", "tok-public"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 2. 同租户 AUDITOR 打开 ADMIN 分享与未标记历史分享 -> 全部 FORBIDDEN
        authenticate("auditor-alpha", "tenant-alpha", ConsoleRoles.AUDITOR);
        assertThatThrownBy(() -> service.sharedConversation("tenant-alpha", "tok-admin"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        assertThatThrownBy(() -> service.sharedConversation("tenant-alpha", "tok-legacy"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 3. 同租户 AUDITOR 打开 PUBLIC 分享 -> 放行且脱敏 L3 PII
        ConsoleAiApplicationService.SharedConversationDetail publicDetail =
                service.sharedConversation("tenant-alpha", "tok-public");
        assertThat(publicDetail.turns()).hasSize(1);
        assertThat(publicDetail.turns().get(0).prompt())
                .doesNotContain("ops@corp.example.com")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_PII);
        assertThat(publicDetail.turns().get(0).response())
                .doesNotContain("13812345678")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_PII);

        // 4. 同租户另一名 ADMIN 打开 ADMIN 分享 -> 放行且脱敏超长引号密码
        authenticate("admin-alpha-2", "tenant-alpha", ConsoleRoles.ADMIN);
        ConsoleAiApplicationService.SharedConversationDetail adminDetail =
                service.sharedConversation("tenant-alpha", "tok-admin");
        assertThat(adminDetail.turns()).hasSize(1);
        assertThat(adminDetail.turns().get(0).response())
                .doesNotContain("SYNTHETIC_")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);

        // 5. 无 AI 权限角色（ROLE_TENANT_USER）直接被拒
        authenticate("basic-alpha", "tenant-alpha", ConsoleRoles.TENANT_USER);
        assertThatThrownBy(() -> service.sharedConversation("tenant-alpha", "tok-public"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("聊天与续问通道: 脱敏未闭合私钥与长密码入模、剥离内部标识、剔除降权历史并阻断实时撤权异步流")
    void shouldRedactOutboundSecretsFilterUnauthorizedHistoryAndEnforceLiveStreamRevocation() {
        aiProperties.getPersistence().setEnabled(true);
        aiProperties.getPersistence().setRetentionDays(7);

        authenticate("auditor-alpha", "tenant-alpha", ConsoleRoles.AUDITOR);
        when(promptGuard.check(anyString()))
                .thenAnswer(inv -> AiPromptGateResult.approved(AiPromptCategory.PLATFORM, inv.getArgument(0)));
        when(knowledgeBase.retrieve(anyString(), any(), any(), anyBoolean())).thenReturn(List.of());

        ConsoleAiTurnEntity adminHistory = new ConsoleAiTurnEntity();
        adminHistory.setAuthScope("ADMIN");
        adminHistory.setPromptText("ADMIN_HISTORY_PROMPT");
        adminHistory.setResponseText("ADMIN_HISTORY_SECRET_WORKERS=42");

        ConsoleAiTurnEntity legacyHistory = new ConsoleAiTurnEntity();
        legacyHistory.setAuthScope(null);
        legacyHistory.setPromptText("LEGACY_HISTORY_PROMPT");
        legacyHistory.setResponseText("LEGACY_HISTORY_RESPONSE");

        ConsoleAiTurnEntity publicHistory = new ConsoleAiTurnEntity();
        publicHistory.setAuthScope("PUBLIC");
        publicHistory.setPromptText("什么是重试？");
        publicHistory.setResponseText("重试会重新调度失败步骤。");

        when(conversationService.beginTurn(any(ConsoleAiTurnStartInput.class)))
                .thenReturn(new ConsoleAiConversationService.StartedTurn(
                        "conv-matrix-1", 4L, List.of(adminHistory, legacyHistory, publicHistory)));

        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        ChatResponse chatResponse = new ChatResponse(
                List.of(new Generation(new AssistantMessage("排查完成。"))),
                ChatResponseMetadata.builder()
                        .usage(new DefaultUsage(80, 20, 100))
                        .build());
        when(callSpec.chatResponse()).thenReturn(chatResponse);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        String pemHeader = String.join(" ", "-----BEGIN", "RSA PRIVATE KEY-----");
        AiChatRequest chatRequest = new AiChatRequest();
        chatRequest.setTenantId("tenant-alpha");
        chatRequest.setContext(Map.of("pageType", "job-instances", "objectType", "JOB_INSTANCE", "objectId", "99881"));
        chatRequest.setPrompt("排查报错 " + pemHeader + "\nUNCLOSED_KEY_BODY_XYZ");

        AiChatResponse response = service.chat(chatRequest, "idem-matrix-1");
        assertThat(response.getAnswer()).contains("排查完成");

        ArgumentCaptor<String> sentPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(sentPromptCaptor.capture());
        String sentPrompt = sentPromptCaptor.getValue();
        assertThat(sentPrompt)
                .doesNotContain("UNCLOSED_KEY_BODY_XYZ")
                .doesNotContain("ADMIN_HISTORY_SECRET_WORKERS")
                .doesNotContain("LEGACY_HISTORY_RESPONSE")
                .doesNotContain("[tenantId]")
                .doesNotContain("[sessionId]")
                .doesNotContain("99881")
                .contains("\"objectId\":\"OBJ_REF\"")
                .contains("什么是重试？")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);

        // 实时撤权：异步流 prepareStream 后数据库禁用账号，execute 前立即拒绝且不再调用模型
        liveAccountState.set(new LiveAccountAuthorities(true, Set.of(ConsoleRoles.AUDITOR)));
        ConsoleAiApplicationService.PreparedStream prepared = service.prepareStream(chatRequest, "idem-matrix-stream");
        liveAccountState.set(new LiveAccountAuthorities(false, Set.of(ConsoleRoles.AUDITOR)));

        assertThatThrownBy(() -> prepared.execute(mock(ConsoleAiApplicationService.StreamObserver.class)))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        verifyNoInteractions(attachmentService);

        // 工具通道外发：getJobInstance 折叠真实内部标识且不暴露 resultSummary
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.jobInstance("tenant-alpha", 1001L))
                .thenReturn(ConsoleJobInstanceResponse.builder()
                        .id(1001L)
                        .tenantId("tenant-alpha")
                        .jobCode("SYNTH_JOB")
                        .instanceNo("SYNTH_INSTANCE")
                        .instanceStatus("FAILED")
                        .failureClass("CONFIG")
                        .traceId("SYNTH_TRACE")
                        .resultSummary("RAW_INTERNAL_SUMMARY")
                        .build());
        ConsoleAiTools aiTools = new ConsoleAiTools("tenant-alpha", queryService, null, 5, false);
        String toolOut = aiTools.getJobInstance(1001L);
        assertThat(toolOut)
                .contains("objectRef=JOB_INST_REF")
                .contains("status=FAILED")
                .doesNotContain("1001")
                .doesNotContain("SYNTH_JOB")
                .doesNotContain("SYNTH_INSTANCE")
                .doesNotContain("SYNTH_TRACE")
                .doesNotContain("RAW_INTERNAL_SUMMARY");
    }

    private void authenticate(String username, String tenantId, String role) {
        liveAccountState.set(new LiveAccountAuthorities(true, Set.of(role)));
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        username, null, List.of(new SimpleGrantedAuthority(role))));
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-" + username, "trace-1", tenantId, username, null, null));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> mockObjectProvider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
