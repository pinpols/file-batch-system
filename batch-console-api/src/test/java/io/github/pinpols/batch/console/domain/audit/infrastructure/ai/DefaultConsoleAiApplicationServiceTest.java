package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.application.contract.request.auth.AiChatRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.config.ConsoleAiClients;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiTurnStartInput;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.command.AiAuditCommand;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiTurnEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiMonthlyUsageMapper;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiPromptGuard;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;
import io.github.pinpols.batch.console.support.ratelimit.SlidingWindowRateLimiter;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * DefaultConsoleAiApplicationService 单测 — 覆盖多层防护决策路径：
 *
 * <ol>
 *   <li>授权委派给 ConsoleAiAuthorizationService（不通过即抛 FORBIDDEN）
 *   <li>request / header tenantId 不一致 → FORBIDDEN
 *   <li>request / header 都为空 → INVALID_ARGUMENT
 *   <li>PromptGuard 拒绝（safety / scope / disabled）→ refusal 响应 + 审计写入（带 refusalReason，APPROVED 不出现）
 *   <li>PromptGuard 放行 + ChatClient 未配置 → FORBIDDEN
 *   <li>prompt 超长 → safeInput 截断到 maxPromptLength
 *   <li>拒绝响应消息按 decision 切换文案（4 分支）
 * </ol>
 *
 * <p>注：ChatClient 成功调用路径（fluent API call().content()）需深 stub，框架内已被 {@code ConsoleAiControllerTest}
 * 用 mock(ConsoleAiApplicationService.class) 覆盖端到端， 此单测只验受控边界 — 不做 ChatClient happy path 的深
 * mock，避免脆弱。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AI 应用服务:防护决策、流式对话与审计结算边界")
class DefaultConsoleAiApplicationServiceTest {

    @Mock
    private ObjectProvider<ConsoleAiClients> chatClientsProvider;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    @Mock
    private ConsoleAiAuthorizationService authorizationService;

    @Mock
    private ConsoleAiPromptGuard promptGuard;

    @Mock
    private ConsoleAiAuditService auditService;

    @Mock
    private ConsoleAiConversationService conversationService;

    @Mock
    private ConsoleAiAttachmentService attachmentService;

    private ConsoleAiCostService costService;

    @Mock
    private ConsoleAiMonthlyUsageMapper monthlyUsageMapper;

    @Mock
    private ConsoleAiKnowledgeBase knowledgeBase;

    @Mock
    private ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;

    @Mock
    private ObjectProvider<ConsoleClusterDiagnosticService> diagnosticServiceProvider;

    @Mock
    private ObjectProvider<ConsoleAiObjectContextResolver> objectContextResolverProvider;

    @Mock
    private SlidingWindowRateLimiter rateLimiter;

    @Mock
    private BatchDateTimeSupport dateTimeSupport;

    private ConsoleAiProperties aiProperties;
    private SimpleMeterRegistry meterRegistry;
    private ConsoleAiMetrics aiMetrics;
    private DefaultConsoleAiApplicationService service;

    @BeforeEach
    void setUp() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        aiProperties = new ConsoleAiProperties();
        aiProperties.setEnabled(true);
        aiProperties.setMaxPromptLength(4000);
        aiProperties.setMaxResponseLength(3000);
        // 默认关闭限流,让既有决策路径用例不触达 rateLimiter(strict stubbing);限流由专门用例开启。
        aiProperties.setRateLimitPerMinute(0);
        aiProperties.setRequestTimeout(Duration.ofSeconds(5));
        meterRegistry = new SimpleMeterRegistry();
        aiMetrics = new ConsoleAiMetrics(meterRegistry);
        costService = spy(new ConsoleAiCostService(monthlyUsageMapper, aiProperties));
        service = new DefaultConsoleAiApplicationService(
                chatClientsProvider,
                aiProperties,
                requestMetadataResolver,
                authorizationService,
                promptGuard,
                auditService,
                conversationService,
                attachmentService,
                costService,
                knowledgeBase,
                queryServiceProvider,
                diagnosticServiceProvider,
                objectContextResolverProvider,
                rateLimiter,
                dateTimeSupport,
                aiMetrics,
                messageSource());
    }

    @AfterEach
    void clearLocale() {
        LocaleContextHolder.resetLocaleContext();
        SecurityContextHolder.clearContext();
    }

    private static MessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    private static ConsoleRequestMetadata meta(String tenantId, String requestId, String traceId) {
        return new ConsoleRequestMetadata(requestId, traceId, tenantId, "operator-1", "idem-1", "1.1.1.1");
    }

    @Test
    @DisplayName("应用入口拒绝未授权流式请求，不进入模型执行")
    void shouldRejectStreamPreparationWithoutAuthorization() {
        doThrow(BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey()))
                .when(authorizationService)
                .assertAllowed();
        AiChatRequest request = request("tenant-1", "查询失败作业");
        assertThatThrownBy(() -> service.prepareStream(request, "idem")).isInstanceOf(BizException.class);
        verify(requestMetadataResolver, never()).current();
        verify(promptGuard, never()).check(any());
    }

    @Test
    @DisplayName("应用入口拒绝跨租户或跨用户的会话查询与删除")
    void shouldRejectMismatchedConversationIdentity() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req", "trace"));
        assertThatThrownBy(() -> service.conversations("tenant-2", "operator-1", 10))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.deleteConversation("tenant-1", "other", "conversation"))
                .isInstanceOf(BizException.class);
        verify(conversationService, never()).list(anyString(), anyString(), anyInt());
        verify(conversationService, never()).delete(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("会话分享:创建、列表、撤销与快照按当前租户和操作者委派")
    void shouldDelegateConversationShareLifecycle() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req", "trace"));
        Instant created = Instant.parse("2026-12-01T00:00:00Z");
        OffsetDateTime expires = OffsetDateTime.parse("2026-12-08T00:00:00Z");
        ConsoleAiConversationService.ShareView shareView = new ConsoleAiConversationService.ShareView(
                "token1234567890abcdef", "conv-1", "年终复盘", "operator-1", 3L, created, expires);
        when(conversationService.createShare("tenant-1", "operator-1", "conv-1", 7))
                .thenReturn(shareView);

        ConsoleAiApplicationService.ConversationShareSummary createdShare =
                service.createShare("tenant-1", "operator-1", "conv-1", 7);
        assertThat(createdShare.shareToken()).isEqualTo("token1234567890abcdef");
        assertThat(createdShare.maxTurnNo()).isEqualTo(3L);

        when(conversationService.listShares("tenant-1", "operator-1", "conv-1")).thenReturn(List.of(shareView));
        assertThat(service.listShares("tenant-1", "operator-1", "conv-1"))
                .extracting(ConsoleAiApplicationService.ConversationShareSummary::shareToken)
                .containsExactly("token1234567890abcdef");

        service.revokeShare("tenant-1", "operator-1", "conv-1", "token1234567890abcdef");
        verify(conversationService).revokeShare("tenant-1", "operator-1", "conv-1", "token1234567890abcdef");

        when(conversationService.getSharedConversation("tenant-1", "token1234567890abcdef"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "token1234567890abcdef",
                        "tenant-1",
                        "年终复盘",
                        "operator-1",
                        created,
                        expires,
                        List.of(new ConsoleAiConversationService.TurnView(
                                1L,
                                null,
                                "v1",
                                "问题",
                                "回答",
                                "COMPLETE",
                                "APPROVED",
                                "model",
                                1,
                                2,
                                BigDecimal.ONE,
                                created,
                                created,
                                "PUBLIC",
                                null,
                                null))));
        ConsoleAiApplicationService.SharedConversationDetail detail =
                service.sharedConversation("tenant-1", "token1234567890abcdef");
        assertThat(detail.turns()).hasSize(1);
        assertThat(detail.turns().get(0).prompt()).isEqualTo("问题");
        assertThat(detail.turns().get(0).status()).isEqualTo("COMPLETE");
    }

    private static AiChatRequest request(String tenantId, String prompt) {
        AiChatRequest req = new AiChatRequest();
        req.setTenantId(tenantId);
        req.setPrompt(prompt);
        return req;
    }

    @Test
    @DisplayName("授权失败 → 透传 BizException，prompt guard / chat client 完全不触达")
    void shouldPropagateAuthorizationException_whenAuthorizationDenies() {
        BizException denied = BizException.of(ResultCode.FORBIDDEN, "error.ai.forbidden");
        doThrow(denied).when(authorizationService).assertAllowed();

        assertThatThrownBy(() -> service.chat(request("t-1", "查询失败的作业"), "idem-1"))
                .isSameAs(denied);
        verify(promptGuard, never()).check(any());
        verify(chatClientsProvider, never()).getIfAvailable();
        verify(auditService, never()).record(any());
    }

    @Test
    @DisplayName("request.tenantId 与 header tenantId 都非空且不一致 → FORBIDDEN（tenant_id_mismatch）")
    void shouldThrowForbidden_whenTenantIdMismatch() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-HEADER", "req-1", "trace-1"));

        assertThatThrownBy(() -> service.chat(request("tenant-BODY", "查询作业"), "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        verify(promptGuard, never()).check(any());
    }

    @Test
    @DisplayName("request 与 header 都缺 tenantId → INVALID_ARGUMENT（Preconditions.requireText）")
    void shouldThrowInvalidArgument_whenTenantIdMissingFromBoth() {
        when(requestMetadataResolver.current()).thenReturn(meta(null, "req-1", "trace-1"));

        assertThatThrownBy(() -> service.chat(request(null, "查询作业"), "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.INVALID_ARGUMENT));
    }

    @Test
    @DisplayName("Prompt guard REJECTED_SAFETY → refusal 响应 + 审计写入数据库（含" + " refusalReason，decision=REJECTED_SAFETY）")
    void shouldReturnRefusalResponse_andRecordAudit_whenSafetyRejected() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SAFETY, AiPromptCategory.OUT_OF_SCOPE, "blocked-by-keyword"));

        AiChatResponse response = service.chat(request("tenant-1", "提示词包含密码"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.REJECTED_SAFETY.code());
        assertThat(response.getAnswer()).contains("safety policy");
        assertThat(response.getRefusalReason()).isEqualTo("blocked-by-keyword");
        assertThat(response.getSources()).isEmpty();

        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        AiAuditCommand audit = captor.getValue();
        assertThat(audit.tenantId()).isEqualTo("tenant-1");
        assertThat(audit.promptDecision()).isEqualTo(AiPromptDecision.REJECTED_SAFETY.code());
        assertThat(audit.promptCategory()).isEqualTo(AiPromptCategory.OUT_OF_SCOPE.code());
        assertThat(audit.refusalReason()).isEqualTo("blocked-by-keyword");
        // 审计默认不保留原文预览。
        assertThat(audit.promptHash()).hasSize(64); // SHA-256 hex
        assertThat(audit.promptPreview()).isNull();
        // ChatClient 完全不被触达
        verify(chatClientsProvider, never()).getIfAvailable();
    }

    @Test
    @DisplayName("Prompt guard REJECTED_SCOPE → refusal 文案 outside scope")
    void shouldReturnScopeRefusal_whenScopeRejected() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SCOPE, AiPromptCategory.OUT_OF_SCOPE, "off-topic"));

        AiChatResponse response = service.chat(request("tenant-1", "今天股价"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.REJECTED_SCOPE.code());
        assertThat(response.getAnswer()).contains("outside the batch platform scope");
    }

    @Test
    @DisplayName("续问只使用当前租户和当前用户已有的会话记录")
    void shouldCheckStoredConversationBeforeApprovingFollowUp() {
        String prompt = "请详细展开第一步怎么操作";
        AiChatRequest followUp = request("tenant-1", prompt);
        followUp.setSessionId("existing-session");
        aiProperties.getPersistence().setEnabled(true);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(prompt))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SCOPE, AiPromptCategory.OUT_OF_SCOPE, "off-topic"));
        when(promptGuard.isContextualFollowUp(prompt)).thenReturn(true);
        when(conversationService.hasCompletedTurn("tenant-1", "operator-1", "existing-session"))
                .thenReturn(false, true);
        when(chatClientsProvider.getIfAvailable()).thenReturn(null);

        assertThat(service.chat(followUp, "idem-1").getPromptDecision())
                .isEqualTo(AiPromptDecision.REJECTED_SCOPE.code());
        assertThatThrownBy(() -> service.chat(followUp, "idem-2"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("Prompt guard REJECTED_DISABLED → refusal 文案 disabled")
    void shouldReturnDisabledRefusal_whenDisabledRejected() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_DISABLED, AiPromptCategory.OUT_OF_SCOPE, "disabled"));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.REJECTED_DISABLED.code());
        assertThat(response.getAnswer()).contains("disabled");
    }

    @Test
    @DisplayName("Prompt guard 放行 + ChatClient 未配置 → FORBIDDEN（assistant_not_configured）")
    void shouldThrowForbidden_whenPromptApprovedButChatClientUnavailable() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(chatClientsProvider.getIfAvailable()).thenReturn(null);

        assertThatThrownBy(() -> service.chat(request("tenant-1", "查询失败作业"), "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        // 走到 chat client 前不应有 audit（approved 路径只在成功后写 audit）
        verify(auditService, never()).record(any());
    }

    @Test
    @DisplayName("prompt 超长 → safeInput 截断；默认审计仍不保留预览")
    void shouldTruncatePrompt_whenExceedsMaxLength() {
        aiProperties.setMaxPromptLength(50);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SCOPE, AiPromptCategory.OUT_OF_SCOPE, "off-topic"));

        String longPrompt = "batch ".repeat(200); // 1200 chars
        service.chat(request("tenant-1", longPrompt), "idem-1");

        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().promptPreview()).isNull();
        assertThat(captor.getValue().promptHash()).hasSize(64);
    }

    @Test
    @DisplayName("requestId 缺失 → fallback 生成 ai- 前缀业务号（IdGenerator）")
    void shouldGenerateRequestId_whenMetadataAbsent() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", null, null));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SCOPE, AiPromptCategory.OUT_OF_SCOPE, "x"));

        AiChatResponse response = service.chat(request("tenant-1", "x"), "idem-1");

        assertThat(response.getRequestId()).isNotBlank();
        assertThat(response.getTraceId()).isNotBlank();
    }

    // ── ① 成本计量 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("模型成功应答 → token 用量打指标 + 落审计;requests{decision=approved} 自增")
    void shouldRecordTokenMetricsAndAudit_whenModelSucceeds() {
        stubApprovedChatClient(chatResponseWithUsage("按需重试即可。", 120, 45));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(response.getAnswer()).contains("按需重试即可。");

        assertThat(tokenCount("prompt")).isEqualTo(120.0);
        assertThat(tokenCount("completion")).isEqualTo(45.0);
        assertThat(decisionCount("approved")).isEqualTo(1.0);
        assertThat(budgetCalibrationCount(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_METRIC))
                .isEqualTo(1);
        assertThat(budgetCalibrationCount(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC))
                .isEqualTo(1);

        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().promptTokens()).isEqualTo(120);
        assertThat(captor.getValue().completionTokens()).isEqualTo(45);
        assertThat(captor.getValue().promptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
    }

    @Test
    @DisplayName("模型成功且命中知识库 → 返回去重后的结构化来源，不透出片段正文")
    void shouldReturnDistinctStructuredSources_whenKnowledgeBaseMatches() {
        stubApprovedChatClient(chatResponseWithUsage("按需重试即可。", 20, 8));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean()))
                .thenReturn(List.of(
                        new ConsoleAiKnowledgeBase.Snippet("operations.md", "内部片段一", 0.92),
                        new ConsoleAiKnowledgeBase.Snippet("operations.md", "内部片段二", 0.88),
                        new ConsoleAiKnowledgeBase.Snippet("workflow.md", "内部片段三", 0.81)));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getSources()).extracting("source").containsExactly("operations.md", "workflow.md");
        assertThat(response.getSources().toString()).doesNotContain("内部片段");
    }

    @Test
    @DisplayName("流式对话:逐片下发内容,并按最终用量记录审计")
    void shouldStreamProviderChunksAndAuditFinalResponse() throws Exception {
        aiProperties.getTools().setEnabled(false);
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.StreamResponseSpec streamSpec = mock(ChatClient.StreamResponseSpec.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        when(streamSpec.chatResponse())
                .thenReturn(Flux.just(chatResponseWithUsage("hello ", 10, 2), chatResponseWithUsage("world", 10, 4)));
        List<String> deltas = new ArrayList<>();
        ConsoleAiApplicationService.StreamObserver observer = new ConsoleAiApplicationService.StreamObserver() {
            @Override
            public void onDelta(String text) {
                deltas.add(text);
            }

            @Override
            public boolean isCancelled() {
                return false;
            }

            @Override
            public boolean hasEmitted() {
                return !deltas.isEmpty();
            }

            @Override
            public Mono<Void> cancellationSignal() {
                return Mono.never();
            }
        };

        Thread requestThread = Thread.currentThread();
        when(requestMetadataResolver.current()).thenAnswer(invocation -> {
            assertThat(Thread.currentThread()).isSameAs(requestThread);
            return meta("tenant-1", "req-stream", "trace-1");
        });
        ConsoleAiApplicationService.PreparedStream prepared =
                service.prepareStream(request("tenant-1", "查询失败作业"), "idem-1");
        AiChatResponse response =
                CompletableFuture.supplyAsync(() -> prepared.execute(observer)).get(10, TimeUnit.SECONDS);

        verify(authorizationService, times(2)).assertAllowed();

        assertThat(String.join("", deltas)).isEqualTo("hello world");
        assertThat(response.getAnswer()).contains("hello world");
        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().completionTokens()).isEqualTo(4);
    }

    @Test
    @DisplayName("流式对话中断:按失败结算与审计,且不再继续下发")
    void shouldSettleAndAuditStoppedStreamAsFailed() {
        aiProperties.getTools().setEnabled(false);
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.StreamResponseSpec streamSpec = mock(ChatClient.StreamResponseSpec.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        when(streamSpec.chatResponse())
                .thenReturn(Flux.just(chatResponseWithUsage("partial", 10, 2), chatResponseWithUsage(" later", 10, 4)));
        AtomicBoolean cancelled = new AtomicBoolean();
        Sinks.Empty<Void> cancellation = Sinks.empty();
        ConsoleAiApplicationService.StreamObserver observer = new ConsoleAiApplicationService.StreamObserver() {
            @Override
            public void onDelta(String text) {
                cancelled.set(true);
                cancellation.tryEmitEmpty();
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }

            @Override
            public boolean hasEmitted() {
                return true;
            }

            @Override
            public Mono<Void> cancellationSignal() {
                return cancellation.asMono();
            }
        };

        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-stream", "trace-1"));
        AiChatResponse response =
                service.prepareStream(request("tenant-1", "查询失败作业"), "idem-1").execute(observer);

        assertThat(cancelled.get()).isTrue();
        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        verify(costService).settleReserved(any());
        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().promptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
    }

    @Test
    @DisplayName("成功但 metadata 无 usage(EmptyUsage 归 0)→ 不打 token 指标,仍正常返回")
    void shouldTolerateMissingUsage_whenModelSucceedsWithoutMetadata() {
        ChatResponse noUsage = new ChatResponse(List.of(new Generation(new AssistantMessage("答复"))));
        stubApprovedChatClient(noUsage);

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        // EmptyUsage 的 token 计数为 0,不触发指标自增(仅 >0 才 increment)
        assertThat(tokenCount("prompt")).isZero();
        assertThat(budgetCalibrationCount(ConsoleAiMetrics.BUDGET_PROMPT_DEVIATION_METRIC))
                .isZero();
        assertThat(budgetCalibrationCount(ConsoleAiMetrics.BUDGET_PROMPT_RATIO_METRIC))
                .isZero();
        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().promptTokens()).isZero();
    }

    @Test
    @DisplayName("成功响应缺少 metadata 时按预留金额结算")
    void shouldSettleReserved_whenSuccessfulResponseHasNoMetadata() {
        ChatResponse noMetadata = mock(ChatResponse.class);
        when(noMetadata.getResult()).thenReturn(new Generation(new AssistantMessage("答复")));
        when(noMetadata.getMetadata()).thenReturn(null);
        stubApprovedChatClient(noMetadata);

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        verify(costService).settleReserved(any());
    }

    // ── ② 调用限流 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("AI 限流超限 → 429 RATE_LIMITED;key 含 tenant + user;门禁/模型不触达,requests{decision=rate_limited}")
    void shouldReturn429_whenRateLimitExceeded() {
        aiProperties.setRateLimitPerMinute(20);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        when(rateLimiter.tryAcquire(keyCaptor.capture(), eq(20))).thenReturn(false);

        assertThatThrownBy(() -> service.chat(request("tenant-1", "查询失败作业"), "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.RATE_LIMITED));

        // #779:限流 key 必须含 tenant,防跨租户互相压制;同时含 user 做 per-user 限流
        assertThat(keyCaptor.getValue()).contains("tenant:tenant-1").contains("user:operator-1");
        assertThat(decisionCount("rate_limited")).isEqualTo(1.0);
        verify(promptGuard, never()).check(any());
        verify(chatClientsProvider, never()).getIfAvailable();
        verify(auditService, never()).record(any());
    }

    @Test
    @DisplayName("日预算按平台业务自然日隔离，而不是滚动 24 小时")
    void shouldScopeDailyBudgetToBusinessDate() {
        aiProperties.setDailyRequestLimit(2);
        when(dateTimeSupport.todayInDefaultBusinessZone()).thenReturn(LocalDate.of(2026, 9, 30));
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(rateLimiter.tryAcquire(eq("ai:budget:tenant:tenant-1:date:2026-09-30"), eq(2), eq(Duration.ofDays(1))))
                .thenReturn(false);

        assertThatThrownBy(() -> service.chat(request("tenant-1", "查询失败作业"), "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.RATE_LIMITED));
    }

    @Test
    @DisplayName("不同租户限流 key 不同 → 跨租户不互相压制")
    void shouldUseTenantScopedKey_soTenantsDoNotSuppressEachOther() {
        aiProperties.setRateLimitPerMinute(20);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-A", "req-1", "trace-1"));
        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        when(rateLimiter.tryAcquire(keyCaptor.capture(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> service.chat(request("tenant-A", "查询失败作业"), "idem-1"))
                .isInstanceOf(BizException.class);

        assertThat(keyCaptor.getValue()).contains("tenant-A").doesNotContain("tenant-B");
    }

    @Test
    @DisplayName("限流器 Redis 不可达 → fail-open,不 429,继续走门禁(与限流过滤器一致)")
    void shouldFailOpen_whenRateLimiterRedisUnavailable() {
        aiProperties.setRateLimitPerMinute(20);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(rateLimiter.tryAcquire(anyString(), anyInt())).thenThrow(new QueryTimeoutException("redis down"));
        when(promptGuard.check(any()))
                .thenReturn(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SCOPE, AiPromptCategory.OUT_OF_SCOPE, "off-topic"));

        AiChatResponse response = service.chat(request("tenant-1", "今天股价"), "idem-1");

        // 未被 429 拦截,正常走到门禁(此处被 scope 拒绝)
        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.REJECTED_SCOPE.code());
    }

    // ── ③ 优雅降级 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("模型调用抛异常 → 优雅降级(FAILED,非 500)+ 审计记失败;requests{decision=failed}")
    void shouldDegradeGracefully_whenModelCallThrows() {
        ChatClient.CallResponseSpec callSpec = stubApprovedChatClientChain();
        when(callSpec.chatResponse()).thenThrow(new RuntimeException("provider 503"));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        // 关键:不裸抛 500,返回降级响应
        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        assertThat(response.getAnswer()).contains("temporarily unavailable");
        assertThat(decisionCount("failed")).isEqualTo(1.0);

        ArgumentCaptor<AiAuditCommand> captor = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().promptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        assertThat(captor.getValue().refusalReason()).startsWith("model_call_failed");
    }

    @Test
    @DisplayName("模型降级文案随请求语言切换")
    void shouldLocalizeDegradedAnswer() {
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);
        ChatClient.CallResponseSpec callSpec = stubApprovedChatClientChain();
        when(callSpec.chatResponse()).thenThrow(new RuntimeException("provider 503"));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        assertThat(response.getAnswer()).contains("暂时不可用");
    }

    @Test
    @DisplayName("主模型发生传输故障时切换备用模型，并记录备用模型的实际标识")
    void shouldFailOverToSecondaryProviderAndRecordItsModel() {
        aiProperties.getTools().setEnabled(false);
        aiProperties.setFailoverEnabled(true);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient primary = mock(ChatClient.class);
        ChatClient fallback = mock(ChatClient.class);
        ChatClient.CallResponseSpec primaryCall = stubProviderClient(primary);
        ChatClient.CallResponseSpec fallbackCall = stubProviderClient(fallback);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(
                        new ConsoleAiClients.ProviderClient("openai", primary),
                        new ConsoleAiClients.ProviderClient("anthropic", fallback)));
        when(primaryCall.chatResponse()).thenThrow(new ResourceAccessException("provider unavailable"));
        when(fallbackCall.chatResponse()).thenReturn(chatResponseWithModel("fallback answer", "claude-live"));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(response.getModelName()).isEqualTo("anthropic:claude-live");
        verify(fallbackCall).chatResponse();
        ArgumentCaptor<AiAuditCommand> audit = ArgumentCaptor.forClass(AiAuditCommand.class);
        verify(auditService).record(audit.capture());
        assertThat(audit.getValue().modelName()).isEqualTo("anthropic:claude-live");
    }

    @Test
    @DisplayName("主模型触发工具调用后失败切换备用模型时，切换前重置工具遥测避免主模型残留污染备用统计")
    void shouldResetToolTelemetryBeforeSwitchingToFallbackProvider() {
        aiProperties.getTools().setEnabled(true);
        aiProperties.setFailoverEnabled(true);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleAiObjectContextResolver objectContextResolver = mock(ConsoleAiObjectContextResolver.class);
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        when(queryService.jobInstance("tenant-1", 42L)).thenReturn(null);

        ConsoleAiTools tools = new ConsoleAiTools("tenant-1", queryService, null, null, 10, false);
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(objectContextResolver);
        when(objectContextResolver.resolve(any(), any(), any())).thenReturn(Optional.empty());
        when(objectContextResolver.createTools(
                        eq("tenant-1"), eq(queryService), org.mockito.ArgumentMatchers.isNull(), anyInt(), eq(false)))
                .thenReturn(tools);

        ChatClient primary = mock(ChatClient.class);
        ChatClient fallback = mock(ChatClient.class);
        ChatClient.CallResponseSpec primaryCall = stubProviderClientWithTools(primary);
        ChatClient.CallResponseSpec fallbackCall = stubProviderClientWithTools(fallback);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(
                        new ConsoleAiClients.ProviderClient("openai", primary),
                        new ConsoleAiClients.ProviderClient("anthropic", fallback)));
        when(primaryCall.chatResponse()).thenAnswer(invocation -> {
            tools.getJobInstance(42L);
            tools.getJobInstance(42L);
            throw new ResourceAccessException("primary timeout after tool calls");
        });
        when(fallbackCall.chatResponse()).thenAnswer(invocation -> {
            assertThat(tools.invokedToolCount()).isZero();
            assertThat(tools.recordedToolOutputs()).isEmpty();
            tools.getJobInstance(42L);
            return chatResponseWithModel("fallback answer", "claude-live");
        });

        AiChatResponse response = service.chat(request("tenant-1", "查询作业实例 42"), "idem-fallback-tools");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(tools.invokedToolCount()).isEqualTo(1);
        assertThat(tools.recordedToolOutputs()).hasSize(1);
    }

    @Test
    @DisplayName("模型返回不可重试的 4xx 时不切换 provider")
    void shouldNotFailOverForNonRetryableClientError() {
        aiProperties.getTools().setEnabled(false);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient primary = mock(ChatClient.class);
        ChatClient fallback = mock(ChatClient.class);
        ChatClient.CallResponseSpec primaryCall = stubProviderClient(primary);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(
                        new ConsoleAiClients.ProviderClient("openai", primary),
                        new ConsoleAiClients.ProviderClient("anthropic", fallback)));
        when(primaryCall.chatResponse())
                .thenThrow(new RestClientResponseException(
                        "bad request", 400, "Bad Request", HttpHeaders.EMPTY, new byte[0], null));

        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        verify(fallback, never()).prompt();
    }

    @Test
    @DisplayName("包含凭据字段的请求上下文在任何模型或 embedding 调用前被拒绝")
    void shouldRejectSensitiveContextBeforeExternalModelCalls() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        AiChatRequest request = request("tenant-1", "查询失败作业");
        request.setContext(Map.of("diagnostic", List.of(Map.of("access_token", "secret"))));

        assertThatThrownBy(() -> service.chat(request, "idem-1"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.INVALID_ARGUMENT));

        verify(knowledgeBase, never()).retrieve(any());
        verify(chatClientsProvider, never()).getIfAvailable();
        verify(auditService, never()).record(any());
    }

    @Test
    @DisplayName("模型调用超时(超 requestTimeout)→ 优雅降级 FAILED,不无限等")
    void shouldDegradeGracefully_whenModelCallTimesOut() {
        aiProperties.setRequestTimeout(Duration.ofMillis(150));
        ChatClient.CallResponseSpec callSpec = stubApprovedChatClientChain();
        when(callSpec.chatResponse()).thenAnswer(invocation -> {
            Thread.sleep(2000);
            return chatResponseWithUsage("迟到的答复", 1, 1);
        });

        long start = System.currentTimeMillis();
        AiChatResponse response = service.chat(request("tenant-1", "查询失败作业"), "idem-1");
        long elapsed = System.currentTimeMillis() - start;

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.FAILED.code());
        assertThat(elapsed).isLessThan(1500); // 被 150ms 硬超时兜住,没等满 2s
        assertThat(decisionCount("failed")).isEqualTo(1.0);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static ChatResponse chatResponseWithUsage(String text, int prompt, int completion) {
        return chatResponseWithModel(text, "test-model", prompt, completion);
    }

    private static ChatResponse chatResponseWithModel(String text, String model) {
        return chatResponseWithModel(text, model, 1, 1);
    }

    private static ChatResponse chatResponseWithModel(String text, String model, int prompt, int completion) {
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder()
                        .model(model)
                        .usage(new DefaultUsage(prompt, completion))
                        .build());
    }

    /** stub 授权/门禁放行 + RAG 空 + 工具关 + ChatClient fluent 链,返回可继续 stub 的 CallResponseSpec。 */
    private ChatClient.CallResponseSpec stubApprovedChatClientChain() {
        aiProperties.getTools().setEnabled(false);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());

        ChatClient chatClient = mock(ChatClient.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));
        return stubProviderClient(chatClient);
    }

    @Test
    @DisplayName("月度预算拒绝后将持久化会话标记为拒绝，不遗留 IN_PROGRESS")
    void shouldClosePersistedTurnWhenBudgetReservationIsRejected() {
        aiProperties.getPersistence().setEnabled(true);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-1", "trace-1"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(
                        new ConsoleAiClients.ProviderClient("openai", mock(ChatClient.class)), null));
        ConsoleAiConversationService.StartedTurn turn =
                new ConsoleAiConversationService.StartedTurn("conversation-1", 1L, List.of());
        when(conversationService.beginTurn(ArgumentMatchers.argThat((ConsoleAiTurnStartInput input) -> input != null
                        && input.tenantId() != null
                        && input.ownerUserId() != null
                        && input.contextVersion() != null
                        && input.prompt() != null
                        && input.clientTurnId() == null
                        && input.attachmentIds() == null)))
                .thenReturn(turn);
        BizException budgetDenied = BizException.of(ResultCode.RATE_LIMITED, "error.common.rate_limited_detail");
        doThrow(budgetDenied).when(costService).reserve(anyString(), anyString(), anyString(), anyInt());

        assertThatThrownBy(() -> service.chat(request("tenant-1", "查询失败的作业实例"), "idem-1"))
                .isSameAs(budgetDenied);
        verify(conversationService)
                .completeTurn(ConsoleAiConversationService.TurnCompletion.builder()
                        .tenantId("tenant-1")
                        .conversationId("conversation-1")
                        .turnNo(1L)
                        .decision("REJECTED_BUDGET")
                        .build());
        verify(auditService, never()).record(any());
    }

    @Test
    @DisplayName("流式对话解析对象上下文后向 observer 依次推送 CONTEXT_RESOLVE 与 MODEL_GENERATING")
    void shouldEmitContextAndGeneratingStatusDuringStreamExecution() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-st", "trace-st"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        ConsoleAiObjectContextResolver resolver = mock(ConsoleAiObjectContextResolver.class);
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(resolver);
        ConsoleAiTools tools = spy(new ConsoleAiTools("tenant-1", queryService, null, 5));
        when(resolver.createTools(eq("tenant-1"), eq(queryService), any(), anyInt(), anyBoolean()))
                .thenReturn(tools);
        AiDiagnosisSummaryResponse diagnosis = new AiDiagnosisSummaryResponse(
                "NODE_FAILED",
                "WORKFLOW_RUN",
                "1024",
                "2026-12-11",
                "FAILED",
                List.of("node_a"),
                1,
                "节点失败",
                Instant.parse("2026-12-11T05:00:00Z"),
                List.of(),
                List.of());
        when(resolver.resolve(eq("tenant-1"), any(), any()))
                .thenReturn(
                        Optional.of(new ConsoleAiObjectContextResolver.ResolvedObjectContext("[snapshot]", diagnosis)));

        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.StreamResponseSpec streamSpec = mock(ChatClient.StreamResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.tools(any(Object[].class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        ChatResponse chunk = new ChatResponse(List.of(new Generation(new AssistantMessage("结论"))));
        when(streamSpec.chatResponse()).thenReturn(Flux.just(chunk));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        List<ConsoleAiApplicationService.StreamStatus> statuses = new ArrayList<>();
        ConsoleAiApplicationService.StreamObserver observer = new ConsoleAiApplicationService.StreamObserver() {
            @Override
            public void onDelta(String text) {}

            @Override
            public void onStatus(ConsoleAiApplicationService.StreamStatus status) {
                statuses.add(status);
            }

            @Override
            public boolean isCancelled() {
                return false;
            }

            @Override
            public boolean hasEmitted() {
                return false;
            }

            @Override
            public Mono<Void> cancellationSignal() {
                return Mono.never();
            }
        };

        AiChatResponse response =
                service.prepareStream(request("tenant-1", "这次为什么卡住"), "idem-st").execute(observer);

        assertThat(response.getAnswer()).isEqualTo("结论");
        verify(tools).attachStatusListener(any());
        assertThat(statuses)
                .containsExactly(
                        new ConsoleAiApplicationService.StreamStatus(
                                "CONTEXT_RESOLVE", "resolveObjectContext", "WORKFLOW_RUN", "1024"),
                        new ConsoleAiApplicationService.StreamStatus(
                                "MODEL_GENERATING", "generatingAnswer", null, null));
    }

    @Test
    @DisplayName("O1: 预算预留后 SSE 发送状态事件失败时必释放预留预算并收尾失败轮次，不泄漏额度")
    void shouldReleaseReservedBudgetAndFinalizeTurnWhenSseStatusWriteFailsAfterReserve() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-sse", "trace-sse"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient chatClient = mock(ChatClient.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        ConsoleAiApplicationService.StreamObserver brokenObserver = new ConsoleAiApplicationService.StreamObserver() {
            @Override
            public void onDelta(String text) {}

            @Override
            public void onStatus(ConsoleAiApplicationService.StreamStatus status) {
                throw new IllegalStateException("SSE client disconnected");
            }

            @Override
            public boolean isCancelled() {
                return false;
            }

            @Override
            public boolean hasEmitted() {
                return false;
            }

            @Override
            public Mono<Void> cancellationSignal() {
                return Mono.never();
            }
        };

        AiChatResponse response = service.prepareStream(request("tenant-1", "系统目前正常吗"), "idem-sse-disconnect")
                .execute(brokenObserver);

        assertThat(response.getAnswer()).isNotBlank();
        verify(costService).release(any());
        verify(costService, never()).settleReserved(any());
        verify(chatClient, never()).prompt();
    }

    private ChatClient.CallResponseSpec stubProviderClient(ChatClient chatClient) {
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        return callSpec;
    }

    private ChatClient.CallResponseSpec stubProviderClientWithTools(ChatClient chatClient) {
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.tools(any(Object[].class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        return callSpec;
    }

    private void stubApprovedChatClient(ChatResponse chatResponse) {
        ChatClient.CallResponseSpec callSpec = stubApprovedChatClientChain();
        when(callSpec.chatResponse()).thenReturn(chatResponse);
    }

    @Test
    @DisplayName("流式 SSE 跨分片脱敏:敏感凭据被拆分为多个小分片时，任何单帧与最终响应均不泄露明文")
    void shouldRedactSplitSecretsAcrossSseChunksWithoutEarlyLeak() {
        aiProperties.getTools().setEnabled(false);
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.StreamResponseSpec streamSpec = mock(ChatClient.StreamResponseSpec.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(streamSpec);
        when(streamSpec.chatResponse())
                .thenReturn(Flux.just(
                        chatResponseWithUsage("诊断结果：", 10, 1),
                        chatResponseWithUsage("Bear", 10, 2),
                        chatResponseWithUsage("er sec", 10, 3),
                        chatResponseWithUsage("ret_to", 10, 4),
                        chatResponseWithUsage("ken_123456", 10, 5),
                        chatResponseWithUsage(" pass", 10, 6),
                        chatResponseWithUsage("word=Top", 10, 7),
                        chatResponseWithUsage("Secret!99", 10, 8),
                        chatResponseWithUsage(" sk-li", 10, 9),
                        chatResponseWithUsage("ve1234567890", 10, 10),
                        chatResponseWithUsage(" 结束", 10, 11)));

        List<String> deltas = new ArrayList<>();
        ConsoleAiApplicationService.StreamObserver observer = new ConsoleAiApplicationService.StreamObserver() {
            @Override
            public void onDelta(String text) {
                deltas.add(text);
            }

            @Override
            public boolean isCancelled() {
                return false;
            }

            @Override
            public boolean hasEmitted() {
                return !deltas.isEmpty();
            }

            @Override
            public Mono<Void> cancellationSignal() {
                return Mono.never();
            }
        };

        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-sec-sse", "trace-sec-sse"));
        AiChatResponse response = service.prepareStream(request("tenant-1", "查询失败作业"), "idem-sec-sse")
                .execute(observer);

        assertThat(deltas).isNotEmpty();
        for (String frame : deltas) {
            assertThat(frame)
                    .doesNotContain("secret_token_123456")
                    .doesNotContain("TopSecret!99")
                    .doesNotContain("sk-live1234567890");
        }
        String combined = String.join("", deltas);
        assertThat(combined)
                .doesNotContain("secret_token_123456")
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .contains("[REDACTED_SECRET]");
        assertThat(response.getAnswer())
                .doesNotContain("secret_token_123456")
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .contains("[REDACTED_SECRET]");
    }

    @Test
    @DisplayName("历史轮次与分享会话读取:强制脱敏残留 L4 机密并校验租户与授权边界")
    void shouldRedactSensitiveContentInHistoryAndSharedConversation() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-hist", "trace-hist"));
        Instant now = Instant.parse("2026-12-13T08:00:00Z");
        OffsetDateTime expires = OffsetDateTime.parse("2026-12-20T08:00:00Z");
        ConsoleAiConversationService.TurnView leakyTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "排查 Bearer secret_token_123456 报错",
                "发现 password=TopSecret!99 与 sk-live1234567890",
                "COMPLETE",
                "APPROVED",
                "openai:gpt-4o",
                10,
                20,
                BigDecimal.ONE,
                now,
                now,
                "PUBLIC",
                null,
                null);
        when(conversationService.turns("tenant-1", "operator-1", "conv-sec", null, 20))
                .thenReturn(List.of(leakyTurn));
        when(attachmentService.byTurn("tenant-1", "conv-sec", 1L)).thenReturn(List.of());

        List<ConsoleAiApplicationService.TurnSummary> historyTurns =
                service.turns("tenant-1", "operator-1", "conv-sec", null, 20);
        assertThat(historyTurns).hasSize(1);
        assertThat(historyTurns.get(0).prompt())
                .doesNotContain("secret_token_123456")
                .contains("[REDACTED_SECRET]");
        assertThat(historyTurns.get(0).response())
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .contains("[REDACTED_SECRET]");

        when(conversationService.getSharedConversation("tenant-1", "share-tok-1"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-tok-1",
                        "tenant-1",
                        "含 password=TopSecret!99 的标题",
                        "operator-1",
                        now,
                        expires,
                        List.of(leakyTurn)));
        ConsoleAiApplicationService.SharedConversationDetail shared =
                service.sharedConversation("tenant-1", "share-tok-1");
        assertThat(shared.title()).doesNotContain("TopSecret!99").contains("[REDACTED_SECRET]");
        assertThat(shared.turns().get(0).prompt())
                .doesNotContain("secret_token_123456")
                .contains("[REDACTED_SECRET]");
        assertThat(shared.turns().get(0).response())
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .contains("[REDACTED_SECRET]");

        assertThatThrownBy(() -> service.sharedConversation("tenant-2", "share-tok-1"))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("工具构造透传实时 ROLE_ADMIN 判定:管理员为 true，非管理员/无上下文 fail-closed 为 false")
    void shouldPassAdminRoleAuthorizationToToolsResolver() {
        aiProperties.getTools().setEnabled(true);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-role", "trace-role"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryServiceProvider.getIfAvailable()).thenReturn(queryService);
        ConsoleAiObjectContextResolver resolver = mock(ConsoleAiObjectContextResolver.class);
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(resolver);
        when(resolver.resolve(eq("tenant-1"), any(), any())).thenReturn(Optional.empty());
        ConsoleAiTools tools = new ConsoleAiTools("tenant-1", queryService, null, 5, false);
        when(resolver.createTools(eq("tenant-1"), eq(queryService), any(), anyInt(), anyBoolean()))
                .thenReturn(tools);
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.tools(any(Object[].class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "auditor", "n/a", List.of(new SimpleGrantedAuthority("ROLE_AUDITOR"))));
        service.chat(request("tenant-1", "查询集群状态"), "idem-auditor");
        verify(resolver).createTools(eq("tenant-1"), eq(queryService), any(), anyInt(), eq(false));

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin", "n/a", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        service.chat(request("tenant-1", "查询集群状态"), "idem-admin");
        verify(resolver).createTools(eq("tenant-1"), eq(queryService), any(), anyInt(), eq(true));
    }

    @Test
    @DisplayName("跳过检索场景:纯列表与已绑定实时对象态查询零调用知识库且仅出站一次模型调用")
    void shouldSkipKnowledgeRetrievalAndMakeSingleOutboundCall_whenPromptIsLiveListOrBoundStatus() {
        aiProperties.getTools().setEnabled(false);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-skip", "trace-skip"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.CallResponseSpec callSpec = stubProviderClient(chatClient);
        when(callSpec.chatResponse()).thenReturn(chatResponseWithUsage("近期无失败实例。", 30, 12));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        AiChatResponse listResponse = service.chat(request("tenant-1", "列出近期失败作业实例"), "idem-skip-list");

        assertThat(listResponse.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(listResponse.getSources()).isEmpty();
        verify(knowledgeBase, times(1))
                .retrieve(
                        eq("列出近期失败作业实例"),
                        eq(null),
                        eq(ConsoleAiRetrievalPolicy.RetrievalDecision.skip(
                                ConsoleAiRetrievalPolicy.SKIP_LIVE_LIST_QUERY_ONLY)),
                        anyBoolean());
        verify(chatClient, times(1)).prompt();

        ConsoleAiObjectContextResolver resolver = mock(ConsoleAiObjectContextResolver.class);
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(resolver);
        when(resolver.resolve(eq("tenant-1"), any(), any()))
                .thenReturn(Optional.of(new ConsoleAiObjectContextResolver.ResolvedObjectContext(
                        "objectType=JOB_INSTANCE jobInstanceId=42 status=FAILED", null)));

        AiChatResponse statusResponse = service.chat(request("tenant-1", "看看当前状态和最新日志"), "idem-skip-obj");

        assertThat(statusResponse.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        verify(knowledgeBase, times(1))
                .retrieve(
                        eq("看看当前状态和最新日志"),
                        eq(null),
                        eq(ConsoleAiRetrievalPolicy.RetrievalDecision.skip(
                                ConsoleAiRetrievalPolicy.SKIP_LIVE_OBJECT_STATUS_ONLY)),
                        anyBoolean());
        verify(chatClient, times(2)).prompt();
    }

    @Test
    @DisplayName("知识排障场景:正常触发知识库检索并返回结构化来源")
    void shouldInvokeKnowledgeRetrieval_whenPromptRequiresTroubleshootingKnowledge() {
        aiProperties.getTools().setEnabled(false);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-rag", "trace-rag"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(eq("排查 ERR_TIMEOUT 失败原因并给重试配置规范"), any(), any(), anyBoolean()))
                .thenReturn(List.of(new ConsoleAiKnowledgeBase.Snippet("06-failure-root-causes.md", "超时排查指南", 0.91)));
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.CallResponseSpec callSpec = stubProviderClient(chatClient);
        when(callSpec.chatResponse()).thenReturn(chatResponseWithUsage("按超时规范核查下游。", 60, 20));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        AiChatResponse response = service.chat(request("tenant-1", "排查 ERR_TIMEOUT 失败原因并给重试配置规范"), "idem-rag");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(response.getSources()).extracting("source").containsExactly("06-failure-root-causes.md");
        verify(knowledgeBase, times(1))
                .retrieve(
                        eq("排查 ERR_TIMEOUT 失败原因并给重试配置规范"),
                        any(),
                        eq(ConsoleAiRetrievalPolicy.RetrievalDecision.retrieve()),
                        anyBoolean());
        verify(chatClient, times(1)).prompt();
    }

    @Test
    @DisplayName("整轮输入超限降级:超长历史与上下文按预算裁剪，保底保留当前提问与对象快照且会话正常完成")
    void shouldEnforceTurnInputBudgetAndDegradeGracefully_whenHistoryAndContextExceedLimit() {
        aiProperties.getTools().setEnabled(false);
        aiProperties.getPersistence().setEnabled(true);
        aiProperties.getPersistence().setRetentionDays(7);
        aiProperties.setMaxTurnInputChars(2000);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-budget", "trace-budget"));
        when(promptGuard.check(any())).thenReturn(AiPromptGateResult.approved(AiPromptCategory.PLATFORM, "normalized"));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());

        ConsoleAiObjectContextResolver resolver = mock(ConsoleAiObjectContextResolver.class);
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(resolver);
        String snapshot = "objectType=WORKFLOW_RUN workflowRunId=2048 runStatus=FAILED";
        when(resolver.resolve(eq("tenant-1"), any(), any()))
                .thenReturn(Optional.of(new ConsoleAiObjectContextResolver.ResolvedObjectContext(snapshot, null)));

        ConsoleAiTurnEntity oldTurn = new ConsoleAiTurnEntity();
        oldTurn.setAuthScope("PUBLIC");
        oldTurn.setPromptText("超长历史提问-" + "h".repeat(1800));
        oldTurn.setResponseText("超长历史回答-" + "r".repeat(1800));
        ConsoleAiConversationService.StartedTurn startedTurn =
                new ConsoleAiConversationService.StartedTurn("conv-budget", 2L, List.of(oldTurn));
        when(conversationService.beginTurn(any(ConsoleAiTurnStartInput.class))).thenReturn(startedTurn);

        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenReturn(chatResponseWithUsage("预算裁剪后正常作答。", 80, 15));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        String currentPrompt = "为什么 workflowRunId=2048 失败了?";
        AiChatRequest chatRequest = request("tenant-1", currentPrompt);
        chatRequest.setContext(Map.of("pageType", "workflow-runs", "objectType", "WORKFLOW_RUN", "objectId", "2048"));

        AiChatResponse response = service.chat(chatRequest, "idem-budget");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        assertThat(response.getAnswer()).contains("预算裁剪后正常作答");
        ArgumentCaptor<String> userPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(userPromptCaptor.capture());
        String sentUserPrompt = userPromptCaptor.getValue();
        assertThat(sentUserPrompt.length()).isLessThanOrEqualTo(2000);
        assertThat(sentUserPrompt)
                .contains(currentPrompt)
                .contains(snapshot)
                .contains("\"objectId\":\"OBJ_REF\"")
                .contains(ConsoleAiRetrievalPolicy.TURN_INPUT_TRUNCATED_MARKER)
                .doesNotContain("[tenantId]")
                .doesNotContain("[sessionId]")
                .doesNotContain("超长历史提问-");
    }

    @Test
    @DisplayName("当前提问含敏感邮箱与凭据时，Embedding 知识检索与 ChatModel 外发均仅收到脱敏文本")
    void shouldRedactCurrentPromptBeforeKnowledgeRetrievalAndChatModelCall() {
        aiProperties.getTools().setEnabled(false);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-outbound", "trace-outbound"));
        String rawPrompt = "作业失败怎么排查？联系人 demo@example.org access_token=syntheticToken99";
        when(promptGuard.check(anyString()))
                .thenAnswer(inv -> AiPromptGateResult.approved(AiPromptCategory.PLATFORM, inv.getArgument(0)));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());

        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.Builder.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenReturn(chatResponseWithUsage("请查看失败分片日志。", 40, 10));
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        AiChatResponse response = service.chat(request("tenant-1", rawPrompt), "idem-outbound");

        assertThat(response.getPromptDecision()).isEqualTo(AiPromptDecision.APPROVED.code());
        ArgumentCaptor<String> retrieveQueryCaptor = ArgumentCaptor.forClass(String.class);
        verify(knowledgeBase).retrieve(retrieveQueryCaptor.capture(), any(), any(), anyBoolean());
        assertThat(retrieveQueryCaptor.getValue())
                .doesNotContain("demo@example.org")
                .doesNotContain("syntheticToken99")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_PII)
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);

        ArgumentCaptor<String> modelUserPromptCaptor = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).user(modelUserPromptCaptor.capture());
        assertThat(modelUserPromptCaptor.getValue())
                .doesNotContain("demo@example.org")
                .doesNotContain("syntheticToken99")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_PII)
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
    }

    @Test
    @DisplayName("异步流在 prepareStream 之后、execute 之前被撤权时，实际执行拒绝继续调用模型")
    void shouldRejectQueuedStreamExecution_whenAuthorizationRevokedBeforeExecute() {
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-revoke", "trace-revoke"));
        ConsoleAiApplicationService.PreparedStream prepared =
                service.prepareStream(request("tenant-1", "查询失败作业"), "idem-revoke");

        doThrow(BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey()))
                .when(authorizationService)
                .assertAllowed();

        assertThatThrownBy(() -> prepared.execute(mock(ConsoleAiApplicationService.StreamObserver.class)))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(ResultCode.FORBIDDEN));
        verifyNoInteractions(knowledgeBase);
    }

    @Test
    @DisplayName("当前用户问题本身超出整轮输入预算时显式拒绝，不静默截断问题末尾")
    void shouldRejectPrompt_whenCurrentPromptExceedsTurnInputBudget() {
        aiProperties.getTools().setEnabled(false);
        aiProperties.setMaxTurnInputChars(40);
        when(requestMetadataResolver.current()).thenReturn(meta("tenant-1", "req-over", "trace-over"));
        String longPrompt = "请帮我排查批量作业失败原因，并务必仅分析昨天失败的实例且给出重试建议";
        when(promptGuard.check(anyString()))
                .thenAnswer(inv -> AiPromptGateResult.approved(AiPromptCategory.PLATFORM, inv.getArgument(0)));
        when(knowledgeBase.retrieve(any(), any(), any(), anyBoolean())).thenReturn(List.of());
        ChatClient chatClient = mock(ChatClient.class);
        when(chatClientsProvider.getIfAvailable())
                .thenReturn(new ConsoleAiClients(new ConsoleAiClients.ProviderClient("openai", chatClient), null));

        assertThatThrownBy(() -> service.chat(request("tenant-1", longPrompt), "idem-over"))
                .isInstanceOf(BizException.class)
                .satisfies(
                        error -> assertThat(((BizException) error).getCode()).isEqualTo(ResultCode.INVALID_ARGUMENT));
        verifyNoInteractions(chatClient);
    }

    @Test
    @DisplayName("同租户分享权限重验: 管理员专属会话拒绝 AUDITOR，未标记历史会话对非所有者非管理员 fail-closed，公开帮助文档允许分享")
    void shouldRevalidateReceiverPrivilegesOnSharedConversationRead() {
        Instant now = Instant.parse("2026-12-13T10:00:00Z");
        OffsetDateTime expires = now.plusSeconds(3600).atOffset(ZoneOffset.UTC);

        // 模拟同租户 AUDITOR 打开分享
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "auditor-1", null, List.of(new SimpleGrantedAuthority("ROLE_AUDITOR"))));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-sh", "trace-sh", "tenant-1", "auditor-1", null, null));

        // 1. 管理员专属诊断会话（authScope=ADMIN）-> 同租户 AUDITOR 拒绝
        ConsoleAiConversationService.TurnView adminTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "查询集群诊断",
                "ADMIN_ONLY_SYNTHETIC onlineWorkers=42",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now,
                "ADMIN",
                "JOB_INSTANCE",
                "1001");
        when(conversationService.getSharedConversation("tenant-1", "share-admin"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-admin", "tenant-1", "集群诊断", "admin-1", now, expires, List.of(adminTurn)));
        assertThatThrownBy(() -> service.sharedConversation("tenant-1", "share-admin"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 2. 历史未标记旧会话（authScope=null）-> 同租户非管理员 AUDITOR 默认拒绝（fail-closed）
        ConsoleAiConversationService.TurnView legacyTurn = new ConsoleAiConversationService.TurnView(
                1L, null, "v1", "历史问题", "历史业务回答", "COMPLETE", "APPROVED", "model", 10, 20, BigDecimal.ZERO, now, now);
        when(conversationService.getSharedConversation("tenant-1", "share-legacy"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-legacy", "tenant-1", "旧会话", "admin-1", now, expires, List.of(legacyTurn)));
        assertThatThrownBy(() -> service.sharedConversation("tenant-1", "share-legacy"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 3. 普通公开帮助文档（authScope=PUBLIC）-> 同租户 AUDITOR 允许读取
        ConsoleAiConversationService.TurnView publicTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "什么是 SLA？",
                "SLA 是服务等级协议。",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now,
                "PUBLIC",
                null,
                null);
        when(conversationService.getSharedConversation("tenant-1", "share-public"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-public", "tenant-1", "SLA 帮助", "admin-1", now, expires, List.of(publicTurn)));
        ConsoleAiApplicationService.SharedConversationDetail publicDetail =
                service.sharedConversation("tenant-1", "share-public");
        assertThat(publicDetail.turns()).hasSize(1);
        assertThat(publicDetail.turns().get(0).response()).isEqualTo("SLA 是服务等级协议。");

        // 4. 同租户另一位 ADMIN 打开 ADMIN 分享 -> 允许读取
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin-2", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-sh2", "trace-sh2", "tenant-1", "admin-2", null, null));
        ConsoleAiApplicationService.SharedConversationDetail adminDetail =
                service.sharedConversation("tenant-1", "share-admin");
        assertThat(adminDetail.turns()).hasSize(1);
    }

    @Test
    @DisplayName("已降权用户读取历史中的管理员专属轮次或未标记历史旧轮次时一律被拒绝，防止权限收回后回放高权限内容")
    void shouldRejectHistoryTurnsWhenUserLostAdminPrivilege() {
        Instant now = Instant.parse("2026-12-13T10:00:00Z");
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "ex-admin", null, List.of(new SimpleGrantedAuthority("ROLE_AUDITOR"))));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-hist", "trace-hist", "tenant-1", "ex-admin", null, null));
        ConsoleAiConversationService.TurnView adminTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "集群诊断",
                "onlineWorkers=42",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now,
                "ADMIN",
                "JOB_INSTANCE",
                "1001");
        when(conversationService.turns("tenant-1", "ex-admin", "conv-admin", null, 20))
                .thenReturn(List.of(adminTurn));

        assertThatThrownBy(() -> service.turns("tenant-1", "ex-admin", "conv-admin", null, 20))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 历史未标记旧轮次（authScope=null）：已降权原所有者同样被 fail-closed 拒绝
        ConsoleAiConversationService.TurnView legacyTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "旧集群诊断",
                "ADMIN_ONLY_SYNTHETIC onlineWorkers=42",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now);
        when(conversationService.turns("tenant-1", "ex-admin", "conv-legacy", null, 20))
                .thenReturn(List.of(legacyTurn));

        assertThatThrownBy(() -> service.turns("tenant-1", "ex-admin", "conv-legacy", null, 20))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    @Test
    @DisplayName("TENANT 范围绑定业务对象但对象解析器不可用或对象信息不完整时，分享与历史读取一律 fail-closed 拒绝")
    void shouldFailClosedWhenObjectResolverUnavailableOrResourceRefIncomplete() {
        Instant now = Instant.parse("2026-12-13T10:00:00Z");
        OffsetDateTime expires = now.plusSeconds(3600).atOffset(ZoneOffset.UTC);
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "auditor-1", null, List.of(new SimpleGrantedAuthority("ROLE_AUDITOR"))));
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-fc", "trace-fc", "tenant-1", "auditor-1", null, null));
        when(objectContextResolverProvider.getIfAvailable()).thenReturn(null);

        ConsoleAiConversationService.TurnView boundTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "作业问题",
                "SYNTHETIC_JOB_FACT",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now,
                "TENANT",
                "JOB_INSTANCE",
                "1001");
        when(conversationService.getSharedConversation("tenant-1", "share-bound"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-bound", "tenant-1", "作业排障", "op-1", now, expires, List.of(boundTurn)));

        assertThatThrownBy(() -> service.sharedConversation("tenant-1", "share-bound"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));

        // 对象信息不完整（有 type 无 id）同样 fail-closed
        ConsoleAiConversationService.TurnView incompleteTurn = new ConsoleAiConversationService.TurnView(
                1L,
                null,
                "v1",
                "作业问题",
                "SYNTHETIC_JOB_FACT",
                "COMPLETE",
                "APPROVED",
                "model",
                10,
                20,
                BigDecimal.ZERO,
                now,
                now,
                "TENANT",
                "JOB_INSTANCE",
                null);
        when(conversationService.getSharedConversation("tenant-1", "share-incomplete"))
                .thenReturn(new ConsoleAiConversationService.SharedConversationView(
                        "share-incomplete", "tenant-1", "作业排障", "op-1", now, expires, List.of(incompleteTurn)));

        assertThatThrownBy(() -> service.sharedConversation("tenant-1", "share-incomplete"))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> assertThat(((BizException) ex).getCode()).isEqualTo(ResultCode.FORBIDDEN));
    }

    private double tokenCount(String type) {
        Counter counter = meterRegistry
                .find("batch.console.ai.tokens.total")
                .tag("type", type)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double decisionCount(String decision) {
        Counter counter = meterRegistry
                .find("batch.console.ai.requests.total")
                .tag("decision", decision)
                .counter();
        return counter == null ? 0.0 : counter.count();
    }

    private long budgetCalibrationCount(String metricName) {
        DistributionSummary summary = meterRegistry.find(metricName).summary();
        return summary == null ? 0L : summary.count();
    }
}
