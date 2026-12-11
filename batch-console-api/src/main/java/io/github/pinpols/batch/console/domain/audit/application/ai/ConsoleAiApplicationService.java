package io.github.pinpols.batch.console.domain.audit.application.ai;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import lombok.Builder;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.request.auth.AiChatRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;

import reactor.core.publisher.Mono;

/** 控制台 AI 对话应用服务：基于 Spring AI 的聊天与审计写入数据库。 */
public interface ConsoleAiApplicationService {

    /** 在请求线程完成授权与身份捕获，返回可交给后台线程执行的对象。 */
    PreparedStream prepareStream(AiChatRequest request, String idempotencyKey);

    interface PreparedStream {
        String requestId();

        AiChatResponse execute(StreamObserver observer);
    }

    /** 流式排错过程的结构化阶段事件，仅携带阶段码与白名单对象标识，不含敏感原文。 */
    record StreamStatus(String phase, String step, String targetType, String targetId) {}

    interface StreamObserver {
        void onDelta(String text);

        default void onStatus(StreamStatus status) {}

        boolean isCancelled();

        boolean hasEmitted();

        Mono<Void> cancellationSignal();
    }

    List<ConversationSummary> conversations(String tenantId, String ownerUserId, int limit);

    PageResponse<ConversationSummary> conversationPage(String tenantId, String ownerUserId, String cursor, int limit);

    List<TurnSummary> turns(String tenantId, String ownerUserId, String conversationId, Long beforeTurnNo, int limit);

    ClientTurnSummary turnByClientId(String tenantId, String ownerUserId, UUID clientTurnId);

    void deleteConversation(String tenantId, String ownerUserId, String conversationId);

    ConversationShareSummary createShare(
            String tenantId, String ownerUserId, String conversationId, Integer expireDays);

    List<ConversationShareSummary> listShares(String tenantId, String ownerUserId, String conversationId);

    void revokeShare(String tenantId, String ownerUserId, String conversationId, String shareToken);

    SharedConversationDetail sharedConversation(String tenantId, String shareToken);

    /** 读取单篇内置知识库 Markdown 文档，供参考来源展开查看。 */
    KnowledgeDocument knowledgeDocument(String source);

    AiCostSummary costSummary(String tenantId, YearMonth month);

    record KnowledgeDocument(String source, String title, String content) {}

    record ConversationSummary(
            String id,
            String title,
            String contextVersion,
            Instant createdAt,
            Instant updatedAt,
            OffsetDateTime expiresAt) {}

    @Builder
    record TurnSummary(
            long turnNo,
            UUID clientTurnId,
            String contextVersion,
            String prompt,
            String response,
            String status,
            String promptDecision,
            String modelName,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd,
            Instant createdAt,
            Instant completedAt,
            List<AttachmentSummary> attachments) {}

    record AttachmentSummary(UUID id, String mediaType, Long byteSize, Integer width, Integer height) {}

    record ClientTurnSummary(String sessionId, TurnSummary turn) {}

    record AiCostSummary(
            YearMonth month,
            long requestCount,
            long promptTokens,
            long completionTokens,
            BigDecimal estimatedCostUsd,
            BigDecimal reservedCostUsd,
            BigDecimal monthlyBudgetUsd) {}

    record ConversationShareSummary(
            String shareToken,
            String conversationId,
            String title,
            String sharedBy,
            long maxTurnNo,
            Instant createdAt,
            OffsetDateTime expiresAt) {}

    record SharedTurnSummary(
            long turnNo,
            String prompt,
            String response,
            String status,
            String promptDecision,
            String modelName,
            Instant createdAt,
            Instant completedAt) {}

    record SharedConversationDetail(
            String shareToken,
            String tenantId,
            String title,
            String sharedBy,
            Instant createdAt,
            OffsetDateTime expiresAt,
            List<SharedTurnSummary> turns) {}
}
