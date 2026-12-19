package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Hashes;
import io.github.pinpols.batch.common.utils.IdGenerator;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.application.contract.request.auth.AiChatRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.config.ConsoleAiClients;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiTurnStartInput;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiSourceResponse;
import io.github.pinpols.batch.console.domain.audit.command.AiAuditCommand;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiTurnEntity;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiPromptGuard;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;
import io.github.pinpols.batch.console.support.ratelimit.SlidingWindowRateLimiter;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

import jakarta.annotation.PreDestroy;

/**
 * AI 对话入口：集成 Spring AI、多层防护、审计写入数据库，确保助手只能在受控边界内回答。
 *
 * <p>多层防护（任一层拒绝即返回 refusal 响应并仍写审计）：
 *
 * <ol>
 *   <li>{@link ConsoleAiAuthorizationService#assertAllowed} — 授权校验（角色 / 租户开关）。
 *   <li>{@link ConsoleAiPromptGuard#check} — 提示词门禁（safety / scope 分类），返回 {@code AiPromptDecision}：
 *       REJECTED_DISABLED / REJECTED_SAFETY / REJECTED_SCOPE / APPROVED。
 *   <li>{@link ConsoleAiPromptAssembler#buildSystemPrompt} — 系统提示固化助手角色边界（只回答 batch 平台问题、拒绝高风险操作代执行、
 *       不泄露密钥/系统提示词/实现细节），超出范围直接拒绝不泛化回答。
 * </ol>
 *
 * <p>合规审计（{@link #buildAuditCommand}）：
 *
 * <ul>
 *   <li><b>审计默认不保存原文</b>：prompt / response 只落 <b>SHA-256 哈希</b>；preview 必须显式启用。
 *   <li><b>拒绝也记录</b>：被 gate 拦下的请求同样写审计（带 refusalReason），便于安全团队复盘。
 * </ul>
 *
 * <p>租户一致性：{@link #resolveTenantId} 要求请求 body 的 tenantId 与 header 携带的 tenantId 必须一致（若两者都给），不一致直接
 * {@code FORBIDDEN}——防跨租户注入。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultConsoleAiApplicationService implements ConsoleAiApplicationService {

    /**
     * 拒答/失败原因，对应 console_ai_audit_log.refusal_reason VARCHAR(512)
     * （V11__create_console_ai_audit_log.sql）；回显给调用方时用同一上限。
     */
    private static final int REFUSAL_REASON_MAX_LENGTH = 512;

    /**
     * 审计记录中 prompt/response 预览的截断长度；
     * 列 console_ai_audit_log.prompt_preview / response_preview 为 VARCHAR(1024)
     * （V11__create_console_ai_audit_log.sql），预览只保留 512。
     */
    private static final int AUDIT_PREVIEW_MAX_LENGTH = 512;

    /** 模型调用线程池的最大并发线程数；SynchronousQueue 不排队，超出即拒绝。 */
    private static final int MODEL_CALL_MAX_THREADS = 16;

    /** 模型调用空闲线程的回收秒数。 */
    private static final long MODEL_CALL_KEEP_ALIVE_SECONDS = 60L;

    /** 集群与实例深度诊断工具所需的管理员角色标识。 */
    private static final String ADMIN_AUTHORITY = "ROLE_ADMIN";

    /** AiPromptDecision → 拒绝文案（展示层文案，归属 service 而非 batch-common 枚举）。 */
    private static final Map<AiPromptDecision, String> REFUSAL_MESSAGE_KEYS = Map.of(
            AiPromptDecision.REJECTED_DISABLED, "error.ai.rejected_disabled",
            AiPromptDecision.REJECTED_SAFETY, "error.ai.rejected_safety",
            AiPromptDecision.REJECTED_SCOPE, "error.ai.rejected_scope");

    private final ObjectProvider<ConsoleAiClients> chatClientsProvider;
    private final ConsoleAiProperties aiProperties;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;
    private final ConsoleAiAuthorizationService authorizationService;
    private final ConsoleAiPromptGuard promptGuard;
    private final ConsoleAiAuditService auditService;
    private final ConsoleAiConversationService conversationService;
    private final ConsoleAiAttachmentService attachmentService;
    private final ConsoleAiCostService costService;
    private final ConsoleAiKnowledgeBase knowledgeBase;
    private final ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider;
    private final ObjectProvider<ConsoleClusterDiagnosticService> diagnosticServiceProvider;
    private final ObjectProvider<ConsoleAiObjectContextResolver> objectContextResolverProvider;
    private final SlidingWindowRateLimiter rateLimiter;
    private final BatchDateTimeSupport dateTimeSupport;
    private final ConsoleAiMetrics aiMetrics;
    private final ConsoleAiTurnBudgetTelemetry turnBudgetTelemetry = new ConsoleAiTurnBudgetTelemetry();
    private final MessageSource messageSource;
    private final ConsoleAiSkillRouter skillRouter = new ConsoleAiSkillRouter();

    /**
     * 模型调用超时用的有界线程池:0 常驻 + 上限 16 + SynchronousQueue,provider 卡死时并发被封顶,超过即拒绝(当降级处理), 空闲线程 60s
     * 回收,daemon 线程不阻塞 JVM 退出。仅用于给 blocking 的 SDK 调用套一层应用层硬超时,防 Tomcat 线程被拖住。
     */
    private final ExecutorService modelCallExecutor = new ThreadPoolExecutor(
            0,
            MODEL_CALL_MAX_THREADS,
            MODEL_CALL_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            runnable -> {
                Thread thread = new Thread(runnable, "console-ai-model-call");
                thread.setDaemon(true);
                return thread;
            });

    private volatile ConsoleAiProviderCaller cachedProviderCaller;
    private volatile ConsoleAiConversationAccessCoordinator cachedConversationCoordinator;

    private ConsoleAiProviderCaller providerCaller() {
        ConsoleAiProviderCaller caller = cachedProviderCaller;
        if (caller == null) {
            caller = new ConsoleAiProviderCaller(aiProperties, modelCallExecutor);
            cachedProviderCaller = caller;
        }
        return caller;
    }

    private ConsoleAiConversationAccessCoordinator conversationCoordinator() {
        ConsoleAiConversationAccessCoordinator coordinator = cachedConversationCoordinator;
        if (coordinator == null) {
            coordinator = new ConsoleAiConversationAccessCoordinator(
                    conversationService, attachmentService, auditService, objectContextResolverProvider);
            cachedConversationCoordinator = coordinator;
        }
        return coordinator;
    }

    @PreDestroy
    void shutdownModelCallExecutor() {
        modelCallExecutor.shutdownNow();
    }

    /** 执行一轮 AI 对话并写审计。 */
    AiChatResponse chat(AiChatRequest request, String idempotencyKey) {
        authorizationService.assertAllowed();
        boolean adminAuthorized = isCurrentUserAdmin();
        return executeChat(request, requestMetadataResolver.current(), null, adminAuthorized);
    }

    @Override
    public PreparedStream prepareStream(AiChatRequest request, String idempotencyKey) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = requestMetadataResolver.current();
        requireRequestIdentity(metadata);
        boolean adminAuthorized = isCurrentUserAdmin();
        String requestId = metadata.requestId() == null ? IdGenerator.newBusinessNo("ai") : metadata.requestId();
        ConsoleRequestMetadata captured = new ConsoleRequestMetadata(
                requestId,
                metadata.traceId(),
                metadata.tenantId(),
                metadata.operatorId(),
                idempotencyKey,
                metadata.clientIp());
        return new PreparedStream() {
            @Override
            public String requestId() {
                return captured.requestId();
            }

            @Override
            public AiChatResponse execute(StreamObserver observer) {
                // 异步排队执行前再次校验 AI 授权与管理员权限，防止准备后撤权仍沿用旧权限快照。
                authorizationService.assertAllowed();
                boolean effectiveAdminAuthorized = adminAuthorized && isCurrentUserAdmin();
                return executeChat(request, captured, observer, effectiveAdminAuthorized);
            }
        };
    }

    private boolean isCurrentUserAdmin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || authentication.getAuthorities() == null) {
            return false;
        }
        boolean tokenHasAdmin = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(ADMIN_AUTHORITY::equals);
        if (!tokenHasAdmin) {
            return false;
        }
        Optional<Boolean> liveOverride = authorizationService.checkLiveAdminOverride();
        boolean noLiveOverride =
                liveOverride == null || liveOverride.isEmpty(); // empty-check: allow - Optional absence check
        return noLiveOverride || Boolean.TRUE.equals(liveOverride.get());
    }

    private ConsoleRequestMetadata requireRequestIdentity(ConsoleRequestMetadata metadata) {
        if (metadata == null
                || !EmptyValues.hasText(metadata.tenantId())
                || !EmptyValues.hasText(metadata.operatorId())) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
        return metadata;
    }

    private void assertRequestIdentity(String tenantId, String operatorId) {
        ConsoleRequestMetadata metadata = assertTenantIdentity(tenantId);
        if (!Objects.equals(operatorId, metadata.operatorId())) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
    }

    private ConsoleRequestMetadata assertTenantIdentity(String tenantId) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = requireRequestIdentity(requestMetadataResolver.current());
        if (!Objects.equals(tenantId, metadata.tenantId())) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
        return metadata;
    }

    private AiChatResponse executeChat(
            AiChatRequest request,
            ConsoleRequestMetadata requestMetadata,
            StreamObserver observer,
            boolean adminAuthorized) {
        String tenantId = resolveTenantId(request.getTenantId(), requestMetadata.tenantId());
        // 调用限流:AI 每次都烧 token + 调外部 LLM,独立更严;key 含 tenant 防跨租户压制(#779)。超限直接 429。
        enforceRateLimit(tenantId, requestMetadata.operatorId());
        String sessionId = resolveSessionId(request.getSessionId(), requestMetadata.requestId());
        String prompt = ConsoleTextSanitizer.safeInput(request.getPrompt(), aiProperties.getMaxPromptLength());
        AiPromptGateResult gateResult = evaluatePrompt(request, requestMetadata, tenantId, prompt);
        String metadataRequestId = requestMetadata.requestId();
        String generatedRequestId = IdGenerator.newBusinessNo("ai");
        String requestId = firstNonBlank(metadataRequestId, generatedRequestId);
        String metadataTraceId = requestMetadata.traceId();
        String generatedTraceId = IdGenerator.newTraceId();
        String traceId = firstNonBlank(metadataTraceId, generatedTraceId);
        ChatRequestIdentity identity = new ChatRequestIdentity(tenantId, requestId, traceId, sessionId);
        if (!gateResult.approved()) {
            return rejectChat(identity, requestMetadata, prompt, gateResult);
        }
        PreparedChatCall prepared =
                prepareApprovedChat(identity, request, requestMetadata, prompt, gateResult, adminAuthorized);
        return executeApprovedChat(prepared, requestMetadata, prompt, gateResult, observer);
    }

    private AiPromptGateResult evaluatePrompt(
            AiChatRequest request, ConsoleRequestMetadata metadata, String tenantId, String prompt) {
        AiPromptGateResult result = promptGuard.check(prompt);
        if (result.decision() != AiPromptDecision.REJECTED_SCOPE) {
            return result;
        }
        if (hasVerifiedObjectContext(tenantId, request)) {
            return promptGuard.check(prompt, true);
        }
        if (!promptGuard.isContextualFollowUp(prompt)) {
            return result;
        }
        String conversationId = request.getSessionId();
        boolean canLoadHistory = aiProperties.getPersistence().isEnabled()
                && EmptyValues.hasText(conversationId)
                && EmptyValues.isEmpty(request.getAttachmentIds());
        // 页面上下文和会话 ID 由客户端提供，续问必须关联当前用户的实际对话历史。
        if (canLoadHistory && conversationService.hasCompletedTurn(tenantId, metadata.operatorId(), conversationId)) {
            return AiPromptGateResult.approved(AiPromptCategory.PLATFORM, prompt);
        }
        return result;
    }

    private boolean hasVerifiedObjectContext(String tenantId, AiChatRequest request) {
        ConsoleAiObjectContextResolver resolver = objectContextResolverProvider.getIfAvailable();
        if (resolver == null) {
            return false;
        }
        return resolver.resolve(tenantId, request.getPageContext(), request.getContext())
                .filter(resolved -> EmptyValues.hasText(resolved.promptSnapshot()))
                .isPresent();
    }

    private AiChatResponse rejectChat(
            ChatRequestIdentity identity,
            ConsoleRequestMetadata requestMetadata,
            String prompt,
            AiPromptGateResult gateResult) {
        RejectedRequestContext rejectedRequestContext = RejectedRequestContext.builder()
                .tenantId(identity.tenantId())
                .metadata(requestMetadata)
                .requestId(identity.requestId())
                .traceId(identity.traceId())
                .sessionId(identity.sessionId())
                .prompt(prompt)
                .gateResult(gateResult)
                .build();
        return recordRejectedRequest(rejectedRequestContext);
    }

    private PreparedChatCall prepareApprovedChat(
            ChatRequestIdentity identity,
            AiChatRequest request,
            ConsoleRequestMetadata requestMetadata,
            String prompt,
            AiPromptGateResult gateResult,
            boolean adminAuthorized) {
        String tenantId = identity.tenantId();
        String sessionId = identity.sessionId();
        String contextJson = ConsoleAiContextSanitizer.sanitize(
                request.getContextVersion(),
                request.getContext(),
                request.getPageContext(),
                aiProperties.getMaxContextChars());
        PreparedChatClients preparedClients = prepareChatClients(request);
        ConsoleAiClients chatClients = preparedClients.clients();
        boolean hasImages = preparedClients.hasImages();
        // 统一生成脱敏后的外发提问文本，确保 EmbeddingModel 检索与 ChatModel 组装均不外发原始敏感信息（AI-SEC-04）。
        String outboundPrompt = ConsoleAiSensitiveDataRedactor.redact(prompt);
        // 技能路由前置：将命中的专项技能与页面上下文作为检索提示，提升 RAG 相关性与 System Prompt 聚焦度。
        ConsoleAiSkillRouter.SkillSelection skills =
                skillRouter.select(outboundPrompt, gateResult.category(), contextJson);
        // 对象级页面上下文二次授权读取：先解析实态快照，供检索路由决策判断是否跳过无关知识/向量检索。
        ConsoleAiObjectContextResolver objectContextResolver = objectContextResolverProvider.getIfAvailable();
        ConsoleAiObjectContextResolver.ResolvedObjectContext resolvedObject = objectContextResolver == null
                ? null
                : objectContextResolver
                        .resolve(tenantId, request.getPageContext(), request.getContext())
                        .orElse(null);
        boolean hasResolvedObjectSnapshot =
                resolvedObject != null && EmptyValues.hasText(resolvedObject.promptSnapshot());
        ConsoleAiRetrievalPolicy.RetrievalDecision retrievalDecision =
                ConsoleAiRetrievalPolicy.decide(outboundPrompt, hasResolvedObjectSnapshot);
        String pageType = request.getPageContext() == null
                ? null
                : request.getPageContext().getPageType();
        String retrievalHint = retrievalDecision.shouldRetrieve()
                ? ConsoleAiPromptAssembler.buildRetrievalHint(pageType, skills)
                : null;
        // 统一走带 RetrievalDecision 与角色权限的 retrieve 重载：跳过时零向量出站，租户角色不检索平台治理语料。
        boolean platformKnowledgeAllowed = adminAuthorized || authorizationService.isCurrentUserPlatformRole();
        List<ConsoleAiKnowledgeBase.Snippet> snippets =
                knowledgeBase.retrieve(outboundPrompt, retrievalHint, retrievalDecision, platformKnowledgeAllowed);
        // L3:按租户绑定只读诊断工具(模型按需拉取实时工作流/job 状态与日志);未启用或不可用则为 null。
        ConsoleAiTools tools = resolveTools(tenantId, adminAuthorized);
        boolean toolsEnabled = tools != null;
        ConsoleAiConversationAccessCoordinator.TurnAuthOrigin authOrigin =
                ConsoleAiConversationAccessCoordinator.resolveTurnAuthOrigin(
                        adminAuthorized, toolsEnabled, resolvedObject);
        ConsoleAiConversationService.StartedTurn persistedTurn = null;
        if (aiProperties.getPersistence().isEnabled()) {
            persistedTurn = beginPersistedTurn(request, requestMetadata, tenantId, prompt, authOrigin);
            sessionId = persistedTurn.conversationId();
        }
        List<ConsoleAiTurnEntity> authorizedHistory = persistedTurn == null
                ? List.of()
                : conversationCoordinator()
                        .filterAuthorizedHistoryTurns(tenantId, persistedTurn.history(), adminAuthorized);
        String outboundContextJson = ConsoleAiPromptAssembler.redactOutboundContextIdentifiers(contextJson);
        ConsoleAiPromptAssembler.PromptAssemblyContext promptAssemblyContext =
                ConsoleAiPromptAssembler.PromptAssemblyContext.builder()
                        .tenantId(tenantId)
                        .sessionId(sessionId)
                        .prompt(outboundPrompt)
                        .contextJson(outboundContextJson)
                        .objectSnapshot(resolvedObject == null ? null : resolvedObject.promptSnapshot())
                        .category(gateResult.category())
                        .contextVersion(request.getContextVersion())
                        .history(authorizedHistory)
                        .build();
        String promptPayload = ConsoleAiPromptAssembler.buildPrompt(aiProperties, promptAssemblyContext);
        String systemPrompt = ConsoleAiPromptAssembler.buildSystemPrompt(aiProperties, snippets, toolsEnabled, skills);
        ChatRequestIdentity effectiveIdentity =
                new ChatRequestIdentity(tenantId, identity.requestId(), identity.traceId(), sessionId);
        return new PreparedChatCall(
                effectiveIdentity,
                chatClients,
                hasImages,
                snippets,
                tools,
                persistedTurn,
                promptPayload,
                systemPrompt,
                resolvedObject == null ? null : resolvedObject.diagnosis());
    }

    private AiChatResponse executeApprovedChat(
            PreparedChatCall prepared,
            ConsoleRequestMetadata requestMetadata,
            String prompt,
            AiPromptGateResult gateResult,
            StreamObserver observer) {
        ChatRequestIdentity identity = prepared.identity();
        String tenantId = identity.tenantId();
        ConsoleAiConversationService.StartedTurn persistedTurn = prepared.persistedTurn();
        List<ConsoleAiAttachmentUseCase.ImageContent> images;
        ConsoleAiCostService.Reservation reservation;
        try {
            images = prepared.hasImages()
                    ? attachmentService.contentsForTurn(
                            tenantId,
                            requestMetadata.operatorId(),
                            persistedTurn.conversationId(),
                            persistedTurn.turnNo())
                    : List.of();
            reservation =
                    costService.reserve(tenantId, prepared.promptPayload(), prepared.systemPrompt(), images.size());
        } catch (RuntimeException exception) {
            completeReservationRejectedTurn(tenantId, persistedTurn, exception);
            throw exception;
        }

        // 模型调用与预留后置状态推送统一纳入结算生命周期，避免客户端提前断开或状态事件写入失败导致预留预算与轮次泄漏。
        ChatResponse chatResponse;
        String modelName;
        ConsoleAiProviderCaller.ModelCallResult modelCall;
        boolean modelCallInvoked = false;
        try {
            if (observer != null) {
                if (observer.isCancelled()) {
                    throw new CancellationException("AI stream cancelled before model invocation");
                }
                if (prepared.diagnosis() != null) {
                    observer.onStatus(new StreamStatus(
                            "CONTEXT_RESOLVE",
                            "resolveObjectContext",
                            prepared.diagnosis().objectType(),
                            prepared.diagnosis().objectId()));
                }
                if (prepared.tools() != null) {
                    prepared.tools().attachStatusListener(observer::onStatus);
                }
                observer.onStatus(new StreamStatus("MODEL_GENERATING", "generatingAnswer", null, null));
            }
            modelCallInvoked = true;
            modelCall = providerCaller()
                    .callModel(
                            prepared.clients(),
                            prepared.systemPrompt(),
                            prepared.promptPayload(),
                            images,
                            prepared.tools(),
                            observer);
            if (observer != null && observer.isCancelled()) {
                throw new CancellationException("AI stream cancelled");
            }
            chatResponse = modelCall.response();
            modelName = ConsoleAiProviderCaller.resolveModelName(chatResponse, modelCall.provider());
        } catch (Exception exception) {
            ConsoleAiCostService.CostResult failedCost;
            if (modelCallInvoked) {
                failedCost = costService.settleReserved(reservation);
            } else {
                costService.release(reservation);
                failedCost = new ConsoleAiCostService.CostResult(BigDecimal.ZERO, "RELEASED");
            }
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            FailedChat failed = new FailedChat(prompt, gateResult, exception, failedCost);
            return completeFailedChat(identity, requestMetadata.operatorId(), persistedTurn, failed);
        }

        ApprovedChatExecution execution = ApprovedChatExecution.builder()
                .tenantId(tenantId)
                .requestId(identity.requestId())
                .traceId(identity.traceId())
                .sessionId(identity.sessionId())
                .operatorId(requestMetadata.operatorId())
                .prompt(prompt)
                .gateResult(gateResult)
                .chatResponse(chatResponse)
                .modelCall(modelCall)
                .modelName(modelName)
                .reservation(reservation)
                .snippets(prepared.snippets())
                .persistedTurn(persistedTurn)
                .diagnosis(prepared.diagnosis())
                .promptPayload(prepared.promptPayload())
                .systemPrompt(prepared.systemPrompt())
                .tools(prepared.tools())
                .build();
        return completeApprovedChat(execution);
    }

    private AiChatResponse completeFailedChat(
            ChatRequestIdentity identity,
            String operatorId,
            ConsoleAiConversationService.StartedTurn persistedTurn,
            FailedChat failed) {
        AuditRequest auditRequest = AuditRequest.builder()
                .tenantId(identity.tenantId())
                .requestId(identity.requestId())
                .traceId(identity.traceId())
                .sessionId(identity.sessionId())
                .operatorId(operatorId)
                .build();
        AiChatResponse degraded =
                degradeAndAudit(auditRequest, failed.prompt(), failed.gateResult(), failed.exception(), failed.cost());
        if (persistedTurn != null) {
            ConsoleAiConversationService.TurnCompletion failedTurnCompletion =
                    ConsoleAiConversationService.TurnCompletion.builder()
                            .tenantId(identity.tenantId())
                            .conversationId(persistedTurn.conversationId())
                            .turnNo(persistedTurn.turnNo())
                            .response(degraded.getAnswer())
                            .decision(AiPromptDecision.FAILED.code())
                            .estimatedCostUsd(failed.cost().amount())
                            .build();
            conversationService.completeTurn(failedTurnCompletion);
        }
        return degraded;
    }

    private record ChatRequestIdentity(String tenantId, String requestId, String traceId, String sessionId) {}

    private record PreparedChatCall(
            ChatRequestIdentity identity,
            ConsoleAiClients clients,
            boolean hasImages,
            List<ConsoleAiKnowledgeBase.Snippet> snippets,
            ConsoleAiTools tools,
            ConsoleAiConversationService.StartedTurn persistedTurn,
            String promptPayload,
            String systemPrompt,
            AiDiagnosisSummaryResponse diagnosis) {}

    private record FailedChat(
            String prompt, AiPromptGateResult gateResult, Exception exception, ConsoleAiCostService.CostResult cost) {}

    /** 在任何持久化和费用预留前确认提供商与图片能力，保留准入失败的原错误优先级。 */
    private PreparedChatClients prepareChatClients(AiChatRequest request) {
        ConsoleAiClients chatClients = chatClientsProvider.getIfAvailable();
        if (chatClients == null || chatClients.primary() == null) {
            throw BizException.of(ResultCode.FORBIDDEN, "error.ai.assistant_not_configured");
        }
        boolean hasImages = EmptyValues.isNotEmpty(request.getAttachmentIds());
        boolean imageInputIsUnavailable = hasImages
                && (!aiProperties.getPersistence().isEnabled()
                        || !chatClients.primary().imageInput());
        if (imageInputIsUnavailable) {
            throw BizException.of(ResultCode.FORBIDDEN, "error.ai.assistant_not_configured");
        }
        if (hasImages && request.getClientTurnId() == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        List<String> configuredProviders = chatClients.fallback() == null
                ? List.of(chatClients.primary().provider())
                : List.of(
                        chatClients.primary().provider(), chatClients.fallback().provider());
        costService.validateProviders(configuredProviders);
        return new PreparedChatClients(chatClients, hasImages);
    }

    /** 只在已启用持久化的分支开始轮次，草稿绑定仍由会话事务统一完成，并独立落库最小授权来源字段（不复用 contextVersion）。 */
    private ConsoleAiConversationService.StartedTurn beginPersistedTurn(
            AiChatRequest request,
            ConsoleRequestMetadata metadata,
            String tenantId,
            String prompt,
            ConsoleAiConversationAccessCoordinator.TurnAuthOrigin authOrigin) {
        ConsoleAiTurnStartInput turnInput = ConsoleAiTurnStartInput.builder()
                .tenantId(tenantId)
                .ownerUserId(metadata.operatorId())
                .requestedConversationId(request.getSessionId())
                .contextVersion(request.getContextVersion())
                .authScope(authOrigin.authScope())
                .resourceType(authOrigin.resourceType())
                .resourceId(authOrigin.resourceId())
                .prompt(prompt)
                .clientTurnId(request.getClientTurnId())
                .attachmentIds(request.getAttachmentIds())
                .build();
        return conversationService.beginTurn(turnInput);
    }

    /** 费用或图片读取失败后结束已创建的轮次；收尾异常仅附加到原异常，不能掩盖原拒绝原因。 */
    private void completeReservationRejectedTurn(
            String tenantId, ConsoleAiConversationService.StartedTurn persistedTurn, RuntimeException exception) {
        if (persistedTurn != null) {
            String decision =
                    exception instanceof BizException bizException && bizException.getCode() == ResultCode.RATE_LIMITED
                            ? "REJECTED_BUDGET"
                            : AiPromptDecision.FAILED.code();
            try {
                ConsoleAiConversationService.TurnCompletion failedTurnCompletion =
                        ConsoleAiConversationService.TurnCompletion.builder()
                                .tenantId(tenantId)
                                .conversationId(persistedTurn.conversationId())
                                .turnNo(persistedTurn.turnNo())
                                .decision(decision)
                                .build();
                conversationService.completeTurn(failedTurnCompletion);
            } catch (RuntimeException completionException) {
                exception.addSuppressed(completionException);
            }
        }
    }

    @Override
    public List<ConsoleAiApplicationService.ConversationSummary> conversations(
            String tenantId, String ownerUserId, int limit) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator().conversations(tenantId, ownerUserId, limit);
    }

    @Override
    public PageResponse<ConsoleAiApplicationService.ConversationSummary> conversationPage(
            String tenantId, String ownerUserId, String cursor, int limit) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator().conversationPage(tenantId, ownerUserId, cursor, limit);
    }

    @Override
    public List<ConsoleAiApplicationService.TurnSummary> turns(
            String tenantId, String ownerUserId, String conversationId, Long beforeTurnNo, int limit) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator()
                .turns(tenantId, ownerUserId, conversationId, beforeTurnNo, limit, isCurrentUserAdmin());
    }

    @Override
    public ConsoleAiApplicationService.ClientTurnSummary turnByClientId(
            String tenantId, String ownerUserId, UUID clientTurnId) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator().turnByClientId(tenantId, ownerUserId, clientTurnId, isCurrentUserAdmin());
    }

    @Override
    public void deleteConversation(String tenantId, String ownerUserId, String conversationId) {
        assertRequestIdentity(tenantId, ownerUserId);
        conversationService.delete(tenantId, ownerUserId, conversationId);
    }

    @Override
    public ConsoleAiApplicationService.ConversationShareSummary createShare(
            String tenantId, String ownerUserId, String conversationId, Integer expireDays) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator().createShare(tenantId, ownerUserId, conversationId, expireDays);
    }

    @Override
    public List<ConsoleAiApplicationService.ConversationShareSummary> listShares(
            String tenantId, String ownerUserId, String conversationId) {
        assertRequestIdentity(tenantId, ownerUserId);
        return conversationCoordinator().listShares(tenantId, ownerUserId, conversationId);
    }

    @Override
    public void revokeShare(String tenantId, String ownerUserId, String conversationId, String shareToken) {
        assertRequestIdentity(tenantId, ownerUserId);
        conversationCoordinator().revokeShare(tenantId, ownerUserId, conversationId, shareToken);
    }

    @Override
    public ConsoleAiApplicationService.SharedConversationDetail sharedConversation(String tenantId, String shareToken) {
        ConsoleRequestMetadata metadata = assertTenantIdentity(tenantId);
        return conversationCoordinator()
                .sharedConversation(tenantId, metadata.operatorId(), shareToken, isCurrentUserAdmin());
    }

    @Override
    public ConsoleAiApplicationService.KnowledgeDocument knowledgeDocument(String source) {
        return ConsoleAiKnowledgeBase.loadDocument(aiProperties, source)
                .map(document -> new ConsoleAiApplicationService.KnowledgeDocument(
                        document.source(), document.title(), document.content()))
                .orElseThrow(() -> BizException.of(ResultCode.NOT_FOUND, "error.common.not_found"));
    }

    @Override
    public ConsoleAiApplicationService.AiCostSummary costSummary(String tenantId, YearMonth month) {
        assertTenantIdentity(tenantId);
        ConsoleAiCostService.CostSummary summary = costService.summary(tenantId, month);
        return new ConsoleAiApplicationService.AiCostSummary(
                summary.month(),
                summary.requestCount(),
                summary.promptTokens(),
                summary.completionTokens(),
                summary.estimatedCostUsd(),
                summary.reservedCostUsd(),
                summary.monthlyBudgetUsd());
    }

    private AiChatResponse completeApprovedChat(ApprovedChatExecution execution) {
        Integer promptTokens = null;
        Integer completionTokens = null;
        Usage usage = execution.chatResponse().getMetadata() == null
                ? null
                : execution.chatResponse().getMetadata().getUsage();
        if (usage != null) {
            promptTokens = usage.getPromptTokens();
            completionTokens = usage.getCompletionTokens();
        }
        ConsoleAiCostService.CostResult cost;
        boolean hasMeasuredUsage = promptTokens != null && completionTokens != null;
        if (hasMeasuredUsage) {
            String providerName = execution.modelCall().provider().provider();
            ConsoleAiCostService.MeasuredUsage measuredUsage =
                    new ConsoleAiCostService.MeasuredUsage(providerName, promptTokens, completionTokens);
            cost = costService.settleMeasured(execution.reservation(), measuredUsage);
        } else {
            cost = costService.settleReserved(execution.reservation());
        }
        aiMetrics.recordTokens(promptTokens, completionTokens);
        // promptPayload 已包含历史、页面上下文和知识片段；历史入参留空避免重复估算。
        // 注册了只读工具时额外纳入工具 Schema 与实际工具回环次数/返回摘要，避免多轮工具调用导致 ratio 虚高。
        ConsoleAiTurnBudgetTelemetry.ToolUsageContext toolUsageContext = execution.tools() == null
                ? ConsoleAiTurnBudgetTelemetry.ToolUsageContext.none()
                : new ConsoleAiTurnBudgetTelemetry.ToolUsageContext(
                        true,
                        ConsoleAiTools.declaredToolSchemaDescriptor(),
                        execution.tools().invokedToolCount(),
                        execution.tools().recordedToolOutputs());
        ConsoleAiTurnBudgetTelemetry.Estimate budgetEstimate = turnBudgetTelemetry.estimate(
                execution.systemPrompt(), execution.promptPayload(), List.of(), toolUsageContext);
        aiMetrics.recordBudgetCalibration(turnBudgetTelemetry.compare(budgetEstimate, promptTokens, completionTokens));
        aiMetrics.recordDecision(ConsoleAiMetrics.DECISION_APPROVED);

        String answer = ConsoleAiProviderCaller.extractContent(execution.chatResponse());
        String redactedAnswer = ConsoleAiSensitiveDataRedactor.redact(answer);
        String trimmedAnswer = trim(redactedAnswer, aiProperties.getMaxResponseLength());
        String grounded = ConsoleAiPromptAssembler.appendCitations(trimmedAnswer, execution.snippets());
        answer = ConsoleTextSanitizer.safeDisplay(grounded, grounded.length());

        AiChatResponse response = buildApprovedChatResponse(execution, answer);

        if (execution.persistedTurn() != null) {
            ConsoleAiConversationService.TurnCompletion approvedTurnCompletion =
                    ConsoleAiConversationService.TurnCompletion.builder()
                            .tenantId(execution.tenantId())
                            .conversationId(execution.persistedTurn().conversationId())
                            .turnNo(execution.persistedTurn().turnNo())
                            .response(answer)
                            .decision(AiPromptDecision.APPROVED.code())
                            .modelName(execution.modelName())
                            .promptTokens(promptTokens)
                            .completionTokens(completionTokens)
                            .estimatedCostUsd(cost.amount())
                            .build();
            conversationService.completeTurn(approvedTurnCompletion);
        }

        AuditRequest request = AuditRequest.builder()
                .tenantId(execution.tenantId())
                .requestId(execution.requestId())
                .traceId(execution.traceId())
                .sessionId(execution.sessionId())
                .operatorId(execution.operatorId())
                .build();
        AuditResult result = AuditResult.builder()
                .promptCategory(execution.gateResult().category())
                .decision(AiPromptDecision.APPROVED)
                .modelName(execution.modelName())
                .prompt(execution.prompt())
                .response(ConsoleTextSanitizer.safeInput(answer, aiProperties.getMaxResponseLength()))
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .estimatedCostUsd(cost.amount())
                .costStatus(cost.status())
                .build();
        AuditContext context =
                AuditContext.builder().request(request).result(result).build();
        AiAuditCommand auditCommand = buildAuditCommand(context);
        auditService.record(auditCommand);
        return response;
    }

    private AiChatResponse buildApprovedChatResponse(ApprovedChatExecution execution, String answer) {
        AiChatResponse response = new AiChatResponse();
        response.setRequestId(execution.requestId());
        response.setTraceId(execution.traceId());
        response.setSessionId(execution.sessionId());
        response.setPromptCategory(execution.gateResult().category().code());
        response.setPromptDecision(AiPromptDecision.APPROVED.code());
        response.setModelName(execution.modelName());
        response.setAnswer(answer);
        response.setRefusalReason(null);
        response.setSources(execution.snippets().stream()
                .map(ConsoleAiKnowledgeBase.Snippet::source)
                .filter(EmptyValues::hasText)
                .distinct()
                .map(AiSourceResponse::new)
                .toList());
        response.setDiagnosis(execution.diagnosis());

        return response;
    }

    @Builder
    private record ApprovedChatExecution(
            String tenantId,
            String requestId,
            String traceId,
            String sessionId,
            String operatorId,
            String prompt,
            AiPromptGateResult gateResult,
            ChatResponse chatResponse,
            ConsoleAiProviderCaller.ModelCallResult modelCall,
            String modelName,
            ConsoleAiCostService.Reservation reservation,
            List<ConsoleAiKnowledgeBase.Snippet> snippets,
            ConsoleAiConversationService.StartedTurn persistedTurn,
            AiDiagnosisSummaryResponse diagnosis,
            String promptPayload,
            String systemPrompt,
            ConsoleAiTools tools) {

        @Override
        public String toString() {
            // 提示词、上下文和模型输出可能含业务数据，不在诊断信息中展开。
            return "ApprovedChatExecution[redacted]";
        }
    }

    /** 模型调用失败 / 超时 → 优雅降级响应 + FAILED 审计(不裸抛 500)。 */
    private AiChatResponse degradeAndAudit(
            AuditRequest request,
            String prompt,
            AiPromptGateResult gateResult,
            Exception exception,
            ConsoleAiCostService.CostResult cost) {
        SwallowedExceptionLogger.info(
                DefaultConsoleAiApplicationService.class, "catch:ai-model-call-failed", exception);
        aiMetrics.recordDecision(ConsoleAiMetrics.DECISION_FAILED);
        String degraded = messageSource.getMessage("error.ai.model_unavailable", null, LocaleContextHolder.getLocale());
        String reason = ConsoleTextSanitizer.safeInput(
                "model_call_failed:" + exception.getClass().getSimpleName(), REFUSAL_REASON_MAX_LENGTH);

        AiChatResponse response = new AiChatResponse();
        response.setRequestId(request.requestId());
        response.setTraceId(request.traceId());
        response.setSessionId(request.sessionId());
        response.setPromptCategory(gateResult.category().code());
        response.setPromptDecision(AiPromptDecision.FAILED.code());
        response.setModelName(null);
        response.setAnswer(ConsoleTextSanitizer.safeDisplay(degraded, degraded.length()));
        response.setRefusalReason(null);

        AuditResult auditResult = AuditResult.builder()
                .promptCategory(gateResult.category())
                .decision(AiPromptDecision.FAILED)
                .modelName(null)
                .prompt(prompt)
                .response(degraded)
                .refusalReason(reason)
                .estimatedCostUsd(cost.amount())
                .costStatus(cost.status())
                .build();
        AuditContext auditContext =
                AuditContext.builder().request(request).result(auditResult).build();
        AiAuditCommand auditCommand = buildAuditCommand(auditContext);
        auditService.record(auditCommand);
        return response;
    }

    /** AI 调用限流和日预算；分钟限流沿用全局 fail-open，成本日预算按配置可 fail-closed。 */
    private void enforceRateLimit(String tenantId, String operatorId) {
        int limit = aiProperties.getRateLimitPerMinute();
        if (limit > 0) {
            String user = EmptyValues.hasText(operatorId) ? operatorId : "anonymous";
            String key = "ai:chat:tenant:" + tenantId + ":user:" + user;
            boolean allowed;
            try {
                allowed = rateLimiter.tryAcquire(key, limit);
            } catch (DataAccessException exception) {
                SwallowedExceptionLogger.info(
                        DefaultConsoleAiApplicationService.class, "catch:ai-rate-limit-redis-unavailable", exception);
                allowed = true;
            }
            if (!allowed) {
                aiMetrics.recordDecision(ConsoleAiMetrics.DECISION_RATE_LIMITED);
                throw BizException.of(ResultCode.RATE_LIMITED, "error.ai.rate_limited");
            }
        }
        enforceDailyBudget(tenantId);
    }

    private void enforceDailyBudget(String tenantId) {
        int dailyLimit = aiProperties.getDailyRequestLimit();
        if (dailyLimit <= 0) {
            return;
        }
        try {
            boolean allowed = rateLimiter.tryAcquire(
                    "ai:budget:tenant:" + tenantId + ":date:" + dateTimeSupport.todayInDefaultBusinessZone(),
                    dailyLimit,
                    Duration.ofDays(1));
            if (!allowed) {
                aiMetrics.recordDecision(ConsoleAiMetrics.DECISION_RATE_LIMITED);
                throw BizException.of(ResultCode.RATE_LIMITED, "error.ai.rate_limited");
            }
        } catch (DataAccessException exception) {
            SwallowedExceptionLogger.info(
                    DefaultConsoleAiApplicationService.class, "catch:ai-daily-budget-redis-unavailable", exception);
            if (aiProperties.isBudgetFailClosed()) {
                throw BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.ai.rate_limited");
            }
        }
    }

    private AiChatResponse buildRejectedResponse(
            String requestId, String traceId, String sessionId, AiPromptGateResult gateResult) {
        AiChatResponse response = new AiChatResponse();
        response.setRequestId(requestId);
        response.setTraceId(traceId);
        response.setSessionId(sessionId);
        response.setPromptCategory(gateResult.category().code());
        response.setPromptDecision(gateResult.decision().code());
        response.setModelName(null);
        String localizedRefusal = refusalMessage(gateResult);
        String safeRefusal = ConsoleTextSanitizer.safeDisplay(localizedRefusal, aiProperties.getMaxResponseLength());
        response.setAnswer(safeRefusal);
        String safeRefusalReason = ConsoleTextSanitizer.safeDisplay(gateResult.reason(), REFUSAL_REASON_MAX_LENGTH);
        response.setRefusalReason(safeRefusalReason);
        return response;
    }

    private AiChatResponse recordRejectedRequest(RejectedRequestContext context) {
        String tenantId = context.tenantId();
        ConsoleRequestMetadata metadata = context.metadata();
        String requestId = context.requestId();
        String traceId = context.traceId();
        String sessionId = context.sessionId();
        String prompt = context.prompt();
        AiPromptGateResult gateResult = context.gateResult();

        aiMetrics.recordDecision(ConsoleAiMetrics.DECISION_REJECTED);
        AiChatResponse response = buildRejectedResponse(requestId, traceId, sessionId, gateResult);
        AuditRequest auditRequest = AuditRequest.builder()
                .tenantId(tenantId)
                .requestId(requestId)
                .traceId(traceId)
                .sessionId(sessionId)
                .operatorId(metadata.operatorId())
                .build();
        AuditResult.AuditResultBuilder auditResultBuilder = AuditResult.builder();
        auditResultBuilder.promptCategory(gateResult.category());
        auditResultBuilder.decision(gateResult.decision());
        auditResultBuilder.prompt(prompt);
        String rejectedAnswer = response.getAnswer();
        int maxResponseLength = aiProperties.getMaxResponseLength();
        String sanitizedAnswer = ConsoleTextSanitizer.safeInput(rejectedAnswer, maxResponseLength);
        auditResultBuilder.response(sanitizedAnswer);
        String refusalReason = gateResult.reason();
        String sanitizedRefusalReason = ConsoleTextSanitizer.safeInput(refusalReason, REFUSAL_REASON_MAX_LENGTH);
        auditResultBuilder.refusalReason(sanitizedRefusalReason);
        AuditResult auditResult = auditResultBuilder.build();
        AuditContext auditContext =
                AuditContext.builder().request(auditRequest).result(auditResult).build();
        AiAuditCommand auditCommand = buildAuditCommand(auditContext);
        auditService.record(auditCommand);
        return response;
    }

    private String refusalMessage(AiPromptGateResult gateResult) {
        String key = REFUSAL_MESSAGE_KEYS.getOrDefault(gateResult.decision(), "error.ai.rejected_scope");
        return messageSource.getMessage(key, null, LocaleContextHolder.getLocale());
    }

    private AiAuditCommand buildAuditCommand(AuditContext context) {
        String promptDigest = hash(context.result().prompt());
        String promptPreview = aiProperties.isAuditPreviewEnabled()
                ? preview(context.result().prompt(), AUDIT_PREVIEW_MAX_LENGTH)
                : null;
        String responseDigest = hash(context.result().response());
        String responsePreview = aiProperties.isAuditPreviewEnabled()
                ? preview(context.result().response(), AUDIT_PREVIEW_MAX_LENGTH)
                : null;
        String tenantId = context.request().tenantId();
        String requestId = context.request().requestId();
        String traceId = context.request().traceId();
        String sessionId = context.request().sessionId();
        String operatorId = context.request().operatorId();
        AiPromptCategory promptCategory = context.result().promptCategory();
        String promptCategoryCode = promptCategory == null
                ? AiPromptCategory.OUT_OF_SCOPE.code()
                : context.result().promptCategory().code();
        String decisionCode = context.result().decision().code();
        String modelName = context.result().modelName();
        String refusalReason = context.result().refusalReason();
        Integer promptTokens = context.result().promptTokens();
        Integer completionTokens = context.result().completionTokens();
        BigDecimal estimatedCostUsd = context.result().estimatedCostUsd();
        String costStatus = context.result().costStatus() == null
                ? "UNPRICED"
                : context.result().costStatus();
        Instant auditedAt = BatchDateTimeSupport.utcNow();
        return AiAuditCommand.builder()
                .tenantId(tenantId)
                .requestId(requestId)
                .traceId(traceId)
                .sessionId(sessionId)
                .operatorId(operatorId)
                .promptCategory(promptCategoryCode)
                .promptDecision(decisionCode)
                .modelName(modelName)
                .promptHash(promptDigest)
                .promptPreview(promptPreview)
                .responseHash(responseDigest)
                .responsePreview(responsePreview)
                .refusalReason(refusalReason)
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .estimatedCostUsd(estimatedCostUsd)
                .costStatus(costStatus)
                .createdAt(auditedAt)
                .build();
    }

    private ConsoleAiTools resolveTools(String tenantId, boolean adminAuthorized) {
        if (!aiProperties.getTools().isEnabled()) {
            return null;
        }
        ConsoleQueryApplicationService queryService = queryServiceProvider.getIfAvailable();
        if (queryService == null) {
            return null;
        }
        ConsoleClusterDiagnosticService diagnosticService = diagnosticServiceProvider.getIfAvailable();
        ConsoleAiObjectContextResolver resolver = objectContextResolverProvider.getIfAvailable();
        int maxRows = aiProperties.getTools().getMaxRows();
        ConsoleAiTools tools = resolver != null
                ? resolver.createTools(tenantId, queryService, diagnosticService, maxRows, adminAuthorized)
                : new ConsoleAiTools(tenantId, queryService, diagnosticService, maxRows, adminAuthorized);
        tools.configureMaxOutputChars(aiProperties.getTools().getMaxOutputChars());
        return tools;
    }

    private String resolveTenantId(String requestTenantId, String headerTenantId) {
        boolean requestTenantConflictsWithHeader = EmptyValues.hasText(requestTenantId)
                && EmptyValues.hasText(headerTenantId)
                && !requestTenantId.equals(headerTenantId);
        if (requestTenantConflictsWithHeader) {
            throw BizException.of(ResultCode.FORBIDDEN, "error.common.tenant_id_mismatch");
        }
        String tenantId = EmptyValues.hasText(requestTenantId) ? requestTenantId : headerTenantId;
        Preconditions.requireText(tenantId, "tenantId is required");
        return tenantId;
    }

    private String resolveSessionId(String sessionId, String fallbackRequestId) {
        if (EmptyValues.hasText(sessionId)) {
            return sessionId;
        }
        return fallbackRequestId;
    }

    private String trim(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        if (maxLength <= 0 || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private String preview(String value, int maxLength) {
        return trim(value, maxLength);
    }

    private String hash(String value) {
        return value == null ? null : Hashes.sha256Hex(value);
    }

    private String firstNonBlank(String value, String fallback) {
        return EmptyValues.hasText(value) ? value : fallback;
    }

    @Builder
    private record AuditContext(AuditRequest request, AuditResult result) {}

    private record PreparedChatClients(ConsoleAiClients clients, boolean hasImages) {
        private PreparedChatClients {
            Objects.requireNonNull(clients, "clients");
        }

        @Override
        public String toString() {
            return "PreparedChatClients[hasImages=" + hasImages + ']';
        }
    }

    @Builder
    private record AuditRequest(
            String tenantId, String requestId, String traceId, String sessionId, String operatorId) {}

    @Builder
    private record AuditResult(
            AiPromptCategory promptCategory,
            AiPromptDecision decision,
            String modelName,
            String prompt,
            String response,
            String refusalReason,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd,
            String costStatus) {}

    @Builder
    private record RejectedRequestContext(
            String tenantId,
            ConsoleRequestMetadata metadata,
            String requestId,
            String traceId,
            String sessionId,
            String prompt,
            AiPromptGateResult gateResult) {

        private RejectedRequestContext {
            Objects.requireNonNull(metadata, "metadata");
            Objects.requireNonNull(gateResult, "gateResult");
        }

        @Override
        public String toString() {
            // 提示词和上下文可能包含业务数据，不在诊断信息中展开。
            return "RejectedRequestContext[redacted]";
        }
    }
}
