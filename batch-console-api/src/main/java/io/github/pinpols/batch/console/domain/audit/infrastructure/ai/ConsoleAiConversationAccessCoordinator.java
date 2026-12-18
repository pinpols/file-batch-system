package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;

import lombok.Builder;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Hashes;
import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver;
import io.github.pinpols.batch.console.application.contract.request.auth.AiPageContextRequest;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase;
import io.github.pinpols.batch.console.domain.audit.command.AiAuditCommand;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiTurnEntity;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSensitiveDataRedactor;
import io.github.pinpols.batch.console.domain.audit.support.ConsoleAiAuditService;

/**
 * 会话历史、分享读写与轮次实时权限复核协调器（从 {@link DefaultConsoleAiApplicationService} 剥离的独立职责）：
 * 统一封装历史轮次/分享链接的 fail-closed 权限复核、脱敏视图映射与分享操作审计。
 */
@RequiredArgsConstructor
class ConsoleAiConversationAccessCoordinator {

    private static final int REFUSAL_REASON_MAX_LENGTH = 512;

    private final ConsoleAiConversationService conversationService;
    private final ConsoleAiAttachmentService attachmentService;
    private final ConsoleAiAuditService auditService;
    private final ObjectProvider<ConsoleAiObjectContextResolver> objectContextResolverProvider;

    record TurnAuthOrigin(String authScope, String resourceType, String resourceId) {}

    List<ConsoleAiApplicationService.ConversationSummary> conversations(
            String tenantId, String ownerUserId, int limit) {
        return conversationService.list(tenantId, ownerUserId, limit).stream()
                .map(ConsoleAiConversationAccessCoordinator::toConversationSummary)
                .toList();
    }

    PageResponse<ConsoleAiApplicationService.ConversationSummary> conversationPage(
            String tenantId, String ownerUserId, String cursor, int limit) {
        PageResponse<ConsoleAiConversationService.ConversationView> page =
                conversationService.page(tenantId, ownerUserId, cursor, limit);
        List<ConsoleAiApplicationService.ConversationSummary> summaries = page.items().stream()
                .map(ConsoleAiConversationAccessCoordinator::toConversationSummary)
                .toList();
        return PageResponse.cursor(summaries, page.pageSize(), page.nextCursor());
    }

    List<ConsoleAiApplicationService.TurnSummary> turns(
            String tenantId,
            String ownerUserId,
            String conversationId,
            Long beforeTurnNo,
            int limit,
            boolean adminAuthorized) {
        List<ConsoleAiConversationService.TurnView> turnViews =
                conversationService.turns(tenantId, ownerUserId, conversationId, beforeTurnNo, limit);
        for (ConsoleAiConversationService.TurnView view : turnViews) {
            if (!isTurnAuthorizedForReader(
                    tenantId, view.authScope(), view.resourceType(), view.resourceId(), adminAuthorized)) {
                throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
            }
        }
        return turnViews.stream()
                .map(view -> toTurnSummary(tenantId, conversationId, view))
                .toList();
    }

    ConsoleAiApplicationService.ClientTurnSummary turnByClientId(
            String tenantId, String ownerUserId, UUID clientTurnId, boolean adminAuthorized) {
        ConsoleAiConversationService.ClientTurnView view =
                conversationService.byClientTurnId(tenantId, ownerUserId, clientTurnId);
        ConsoleAiConversationService.TurnView turn = view.turn();
        if (!isTurnAuthorizedForReader(
                tenantId, turn.authScope(), turn.resourceType(), turn.resourceId(), adminAuthorized)) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
        ConsoleAiApplicationService.TurnSummary turnSummary = toTurnSummary(tenantId, view.conversationId(), turn);
        return new ConsoleAiApplicationService.ClientTurnSummary(view.conversationId(), turnSummary);
    }

    ConsoleAiApplicationService.ConversationShareSummary createShare(
            String tenantId, String ownerUserId, String conversationId, Integer expireDays) {
        ConsoleAiConversationService.ShareView view =
                conversationService.createShare(tenantId, ownerUserId, conversationId, expireDays);
        recordShareAudit(ShareAuditEvent.builder()
                .tenantId(tenantId)
                .operatorId(ownerUserId)
                .conversationId(conversationId)
                .shareToken(view.shareToken())
                .category("SHARE_CREATE")
                .decision("APPROVED")
                .build());
        return toShareSummary(view);
    }

    List<ConsoleAiApplicationService.ConversationShareSummary> listShares(
            String tenantId, String ownerUserId, String conversationId) {
        return conversationService.listShares(tenantId, ownerUserId, conversationId).stream()
                .map(ConsoleAiConversationAccessCoordinator::toShareSummary)
                .toList();
    }

    void revokeShare(String tenantId, String ownerUserId, String conversationId, String shareToken) {
        conversationService.revokeShare(tenantId, ownerUserId, conversationId, shareToken);
        recordShareAudit(ShareAuditEvent.builder()
                .tenantId(tenantId)
                .operatorId(ownerUserId)
                .conversationId(conversationId)
                .shareToken(shareToken)
                .category("SHARE_REVOKE")
                .decision("APPROVED")
                .build());
    }

    ConsoleAiApplicationService.SharedConversationDetail sharedConversation(
            String tenantId, String operatorId, String shareToken, boolean receiverIsAdmin) {
        ConsoleAiConversationService.SharedConversationView view;
        try {
            view = conversationService.getSharedConversation(tenantId, shareToken);
        } catch (BizException ex) {
            recordShareAudit(ShareAuditEvent.builder()
                    .tenantId(tenantId)
                    .operatorId(operatorId)
                    .shareToken(shareToken)
                    .category("SHARE_READ")
                    .decision("REJECTED_ACCESS")
                    .refusalReason(ex.getMessageKey())
                    .build());
            throw ex;
        }
        if (view == null || !Objects.equals(tenantId, view.tenantId())) {
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
        if (!isSharedConversationAuthorized(tenantId, view.turns(), receiverIsAdmin)) {
            recordShareAudit(ShareAuditEvent.builder()
                    .tenantId(tenantId)
                    .operatorId(operatorId)
                    .shareToken(shareToken)
                    .category("SHARE_READ")
                    .decision("REJECTED_ACCESS")
                    .refusalReason("share_receiver_privilege_insufficient")
                    .build());
            throw BizException.of(ResultCode.FORBIDDEN, ResultCode.FORBIDDEN.detailKey());
        }
        String safeTitle = ConsoleAiSensitiveDataRedactor.redact(view.title());
        List<ConsoleAiApplicationService.SharedTurnSummary> turns = view.turns().stream()
                .map(ConsoleAiConversationAccessCoordinator::toSharedTurnSummary)
                .toList();
        return new ConsoleAiApplicationService.SharedConversationDetail(
                view.shareToken(),
                view.tenantId(),
                safeTitle,
                view.sharedBy(),
                view.createdAt(),
                view.expiresAt(),
                turns);
    }

    static TurnAuthOrigin resolveTurnAuthOrigin(
            boolean adminAuthorized,
            boolean toolsEnabled,
            ConsoleAiObjectContextResolver.ResolvedObjectContext resolvedObject) {
        String resourceType = null;
        String resourceId = null;
        if (resolvedObject != null && resolvedObject.diagnosis() != null) {
            if (EmptyValues.hasText(resolvedObject.diagnosis().objectType())) {
                resourceType = resolvedObject.diagnosis().objectType().trim().toUpperCase(Locale.ROOT);
            }
            if (EmptyValues.hasText(resolvedObject.diagnosis().objectId())) {
                resourceId = resolvedObject.diagnosis().objectId().trim();
            }
        }
        boolean hasBusinessContext = toolsEnabled || resolvedObject != null;
        if (!hasBusinessContext) {
            return new TurnAuthOrigin("PUBLIC", null, null);
        }
        return new TurnAuthOrigin(adminAuthorized ? "ADMIN" : "TENANT", resourceType, resourceId);
    }

    List<ConsoleAiTurnEntity> filterAuthorizedHistoryTurns(
            String tenantId, List<ConsoleAiTurnEntity> history, boolean adminAuthorized) {
        if (EmptyValues.isEmpty(history)) {
            return history;
        }
        return history.stream()
                .filter(turn -> turn != null
                        && isTurnAuthorizedForReader(
                                tenantId,
                                turn.getAuthScope(),
                                turn.getResourceType(),
                                turn.getResourceId(),
                                adminAuthorized))
                .toList();
    }

    private boolean isSharedConversationAuthorized(
            String tenantId, List<ConsoleAiConversationService.TurnView> turns, boolean receiverIsAdmin) {
        if (EmptyValues.isEmpty(turns)) {
            return receiverIsAdmin;
        }
        for (ConsoleAiConversationService.TurnView turn : turns) {
            if (turn == null) {
                continue;
            }
            if (!isTurnAuthorizedForReader(
                    tenantId, turn.authScope(), turn.resourceType(), turn.resourceId(), receiverIsAdmin)) {
                return false;
            }
        }
        return true;
    }

    private boolean isTurnAuthorizedForReader(
            String tenantId, String authScope, String resourceType, String resourceId, boolean readerIsAdmin) {
        if (readerIsAdmin) {
            return true;
        }
        if ("PUBLIC".equals(authScope)) {
            return true;
        }
        if ("TENANT".equals(authScope)) {
            boolean hasType = EmptyValues.hasText(resourceType);
            boolean hasId = EmptyValues.hasText(resourceId);
            if (hasType || hasId) {
                if (!hasType || !hasId) {
                    return false;
                }
                ConsoleAiObjectContextResolver resolver = objectContextResolverProvider.getIfAvailable();
                if (resolver == null) {
                    return false;
                }
                AiPageContextRequest checkContext = new AiPageContextRequest();
                checkContext.setObjectType(resourceType);
                checkContext.setObjectId(resourceId);
                return resolver.resolve(tenantId, checkContext, null).isPresent();
            }
            return true;
        }
        return false;
    }

    private ConsoleAiApplicationService.TurnSummary toTurnSummary(
            String tenantId, String conversationId, ConsoleAiConversationService.TurnView view) {
        List<ConsoleAiAttachmentUseCase.AttachmentView> turnAttachments =
                attachmentService.byTurn(tenantId, conversationId, view.turnNo());
        List<ConsoleAiApplicationService.AttachmentSummary> attachments = turnAttachments.stream()
                .map(item -> new ConsoleAiApplicationService.AttachmentSummary(
                        item.id(), item.mediaType(), item.byteSize(), item.width(), item.height()))
                .toList();
        return ConsoleAiApplicationService.TurnSummary.builder()
                .turnNo(view.turnNo())
                .clientTurnId(view.clientTurnId())
                .contextVersion(view.contextVersion())
                .prompt(ConsoleAiSensitiveDataRedactor.redact(view.prompt()))
                .response(ConsoleAiSensitiveDataRedactor.redact(view.response()))
                .status(view.status())
                .promptDecision(view.promptDecision())
                .modelName(view.modelName())
                .promptTokens(view.promptTokens())
                .completionTokens(view.completionTokens())
                .estimatedCostUsd(view.estimatedCostUsd())
                .createdAt(view.createdAt())
                .completedAt(view.completedAt())
                .attachments(attachments)
                .build();
    }

    private void recordShareAudit(ShareAuditEvent event) {
        String tokenDigest = EmptyValues.hasText(event.shareToken()) ? Hashes.sha256Hex(event.shareToken()) : null;
        AiAuditCommand command = AiAuditCommand.builder()
                .tenantId(event.tenantId())
                .requestId(UUID.randomUUID().toString())
                .sessionId(event.conversationId())
                .operatorId(event.operatorId())
                .promptCategory(event.category())
                .promptDecision(event.decision())
                .promptHash(tokenDigest)
                .refusalReason(
                        EmptyValues.hasText(event.refusalReason())
                                ? ConsoleTextSanitizer.safeInput(event.refusalReason(), REFUSAL_REASON_MAX_LENGTH)
                                : null)
                .costStatus("UNPRICED")
                .createdAt(BatchDateTimeSupport.utcNow())
                .build();
        auditService.record(command);
    }

    private static ConsoleAiApplicationService.ConversationSummary toConversationSummary(
            ConsoleAiConversationService.ConversationView view) {
        String safeTitle = ConsoleAiSensitiveDataRedactor.redact(view.title());
        return new ConsoleAiApplicationService.ConversationSummary(
                view.id(), safeTitle, view.contextVersion(), view.createdAt(), view.updatedAt(), view.expiresAt());
    }

    private static ConsoleAiApplicationService.SharedTurnSummary toSharedTurnSummary(
            ConsoleAiConversationService.TurnView turn) {
        String safePrompt = ConsoleAiSensitiveDataRedactor.redact(turn.prompt());
        String safeResponse = ConsoleAiSensitiveDataRedactor.redact(turn.response());
        return new ConsoleAiApplicationService.SharedTurnSummary(
                turn.turnNo(),
                safePrompt,
                safeResponse,
                turn.status(),
                turn.promptDecision(),
                turn.modelName(),
                turn.createdAt(),
                turn.completedAt());
    }

    private static ConsoleAiApplicationService.ConversationShareSummary toShareSummary(
            ConsoleAiConversationService.ShareView view) {
        String safeTitle = ConsoleAiSensitiveDataRedactor.redact(view.title());
        return new ConsoleAiApplicationService.ConversationShareSummary(
                view.shareToken(),
                view.conversationId(),
                safeTitle,
                view.sharedBy(),
                view.maxTurnNo(),
                view.createdAt(),
                view.expiresAt());
    }

    @Builder
    private record ShareAuditEvent(
            String tenantId,
            String operatorId,
            String conversationId,
            String shareToken,
            String category,
            String decision,
            String refusalReason) {}
}
