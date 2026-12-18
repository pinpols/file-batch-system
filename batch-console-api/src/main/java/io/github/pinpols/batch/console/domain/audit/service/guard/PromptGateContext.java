package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Locale;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;

/** 单次提示词门禁评估上下文（不可变快照）。 */
public record PromptGateContext(
        String normalized,
        String normalizedLower,
        String scopeText,
        String scopeLower,
        boolean hasBoundObjectContext,
        ConsoleAiProperties properties,
        ConsoleAiGuardRuleSet rules) {

    public boolean containsInFullText(String keyword) {
        return contains(normalized, normalizedLower, keyword);
    }

    public boolean containsInScopeText(String keyword) {
        return contains(scopeText, scopeLower, keyword);
    }

    private static boolean contains(String text, String lower, String keyword) {
        if (EmptyValues.isBlank(keyword)) {
            return false;
        }
        return text.contains(keyword) || lower.contains(keyword.toLowerCase(Locale.ROOT));
    }
}
