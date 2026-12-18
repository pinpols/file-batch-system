package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;

import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/**
 * 提示词门禁责任链节点：
 * 返回非空表示已做出明确放行或拒绝决策，返回 empty 表示交由下一条规则继续判定。
 */
@FunctionalInterface
public interface PromptGateRule {

    Optional<AiPromptGateResult> evaluate(PromptGateContext context);
}
