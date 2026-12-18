package io.github.pinpols.batch.console.application.audit.context;

import java.util.Optional;

import io.github.pinpols.batch.console.application.audit.ConsoleAiObjectContextResolver.ResolvedObjectContext;

/**
 * AI 对象级上下文解析策略端口（Strategy + Registry）：
 * 每类白名单对象各自实现本接口，严格按当前认证租户做二次查库并返回脱敏快照；
 * 不存在或跨租户对象统一返回 empty，不泄露对象存在性。
 */
public interface AiObjectContextProvider {

    String supportedObjectType();

    Optional<ResolvedObjectContext> resolve(String tenantId, long objectId);
}
