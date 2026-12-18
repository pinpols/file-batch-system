package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/** 绑定运行态对象上下文放行规则：已通过安全与离题检查且绑定有效租户对象时允许口语化排障提问。 */
public final class BoundObjectContextPromptRule implements PromptGateRule {

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        if (context.hasBoundObjectContext()) {
            AiPromptGateResult approved =
                    AiPromptGateResult.approved(AiPromptCategory.OPERATIONS, context.normalized());
            return Optional.of(approved);
        }
        return Optional.empty();
    }
}
