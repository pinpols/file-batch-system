package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Optional;

import io.github.pinpols.batch.common.enums.AiPromptCategory;

/**
 * 领域端口：AI 输入提示词的轻量语义相关性路由。
 *
 * <p>仅在规则词典与已绑定运行态对象均未命中、且已通过安全与离题拦截后调用，
 * 由基础设施层复用现有 {@code EmbeddingModel} 实现，未启用或异常时静默返回 empty。
 */
public interface ConsoleAiSemanticScopeMatcher {

    Optional<AiPromptCategory> match(String scopeText);
}
