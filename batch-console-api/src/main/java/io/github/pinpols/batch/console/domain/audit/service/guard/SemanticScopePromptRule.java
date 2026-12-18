package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;
import java.util.function.Supplier;

import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiSemanticScopeMatcher;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/** 语义路由兜底规则：仅在词法与绑定对象均未命中时调用可选语义匹配器。 */
public final class SemanticScopePromptRule implements PromptGateRule {

    private final Supplier<ConsoleAiSemanticScopeMatcher> matcherSupplier;

    public SemanticScopePromptRule(Supplier<ConsoleAiSemanticScopeMatcher> matcherSupplier) {
        this.matcherSupplier = matcherSupplier;
    }

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        ConsoleAiSemanticScopeMatcher matcher = matcherSupplier == null ? null : matcherSupplier.get();
        if (matcher == null) {
            return Optional.empty();
        }
        return matcher.match(context.scopeText())
                .map(category -> AiPromptGateResult.approved(category, context.normalized()));
    }
}
