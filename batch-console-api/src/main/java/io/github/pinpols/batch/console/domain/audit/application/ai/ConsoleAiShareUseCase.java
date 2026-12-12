package io.github.pinpols.batch.console.domain.audit.application.ai;

import java.util.List;

import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService.ConversationShareSummary;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService.SharedConversationDetail;

/**
 * AI 会话分享用例端口（从 {@link ConsoleAiApplicationService} 拆出的独立职责边界，承接 BE-AI-REV-4）。
 *
 * <p>负责分享链接的创建、查询、撤销与受限读取；读取分享内容时必须按接收者当前权限复核来源对象可见性。
 */
public interface ConsoleAiShareUseCase {

    ConversationShareSummary createShare(
            String tenantId, String ownerUserId, String conversationId, Integer expireDays);

    List<ConversationShareSummary> listShares(String tenantId, String ownerUserId, String conversationId);

    void revokeShare(String tenantId, String ownerUserId, String conversationId, String shareToken);

    SharedConversationDetail sharedConversation(String tenantId, String shareToken);
}
