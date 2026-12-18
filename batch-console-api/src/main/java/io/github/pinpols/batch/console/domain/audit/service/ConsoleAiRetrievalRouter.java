package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy.RetrievalDecision;
import io.github.pinpols.batch.console.domain.audit.service.guard.ConsoleAiGuardRuleSet;

/**
 * Console AI 检索路由器（单一职责）：按提问意图与对象快照决定是否跳过 RAG 知识/向量检索。
 * 词表统一来自 {@link ConsoleAiGuardRuleSet}，避免在业务类中重复硬编码。
 */
public final class ConsoleAiRetrievalRouter {

    private static final Pattern SMALL_TALK_STRIP_PATTERN = Pattern.compile("[\\s!！。.,，~～]+");
    private static final Pattern ERROR_CODE_PATTERN = Pattern.compile(
            "(?:^|[^A-Za-z0-9_])(?:[A-Z][A-Z0-9]{1,12}_[A-Z0-9_]{2,}|ERR[-_]?\\d{2,})(?:$|[^A-Za-z0-9_])");
    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile(
            "(?:^|[^a-z0-9_])(?:batch|console|file|job|workflow|trigger|outbox|alert|audit|dq)_[a-z0-9_]+");

    private ConsoleAiRetrievalRouter() {}

    public static RetrievalDecision decide(String prompt, boolean hasResolvedObjectSnapshot) {
        if (EmptyValues.isBlank(prompt)) {
            return RetrievalDecision.skip(ConsoleAiRetrievalPolicy.SKIP_BLANK_PROMPT);
        }
        ConsoleAiGuardRuleSet rules = ConsoleAiGuardRuleSet.defaultRuleSet();
        String trimmed = prompt.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if (isExplicitSmallTalk(lower, rules)) {
            return RetrievalDecision.skip(ConsoleAiRetrievalPolicy.SKIP_SHORT_SMALL_TALK);
        }
        if (hasErrorCodeOrTableName(trimmed) || containsAny(lower, rules.retrievalKnowledgeKeywords())) {
            return RetrievalDecision.retrieve();
        }
        if (hasResolvedObjectSnapshot && containsAny(lower, rules.retrievalLiveObjectStateKeywords())) {
            return RetrievalDecision.skip(ConsoleAiRetrievalPolicy.SKIP_LIVE_OBJECT_STATUS_ONLY);
        }
        if (isPureLiveListQuery(lower, rules)) {
            return RetrievalDecision.skip(ConsoleAiRetrievalPolicy.SKIP_LIVE_LIST_QUERY_ONLY);
        }
        return RetrievalDecision.retrieve();
    }

    private static boolean isPureLiveListQuery(String lower, ConsoleAiGuardRuleSet rules) {
        if (containsAny(lower, rules.retrievalLiveListPhrases())) {
            return true;
        }
        boolean hasListVerb = containsAny(lower, rules.retrievalListVerbKeywords());
        boolean hasLiveTarget = lower.contains("失败")
                || lower.contains("告警")
                || lower.contains("队列")
                || lower.contains("failed")
                || lower.contains("alert")
                || lower.contains("queue");
        return hasListVerb && hasLiveTarget;
    }

    private static boolean hasErrorCodeOrTableName(String raw) {
        if (ERROR_CODE_PATTERN.matcher(raw).find()) {
            return true;
        }
        return TABLE_NAME_PATTERN.matcher(raw.toLowerCase(Locale.ROOT)).find();
    }

    private static boolean isExplicitSmallTalk(String lower, ConsoleAiGuardRuleSet rules) {
        if (lower.indexOf('?') >= 0 || lower.indexOf('？') >= 0) {
            return false;
        }
        String normalized = SMALL_TALK_STRIP_PATTERN.matcher(lower).replaceAll("");
        return rules.retrievalSmallTalkPhrases().contains(normalized)
                || rules.retrievalSmallTalkPhrases().contains(lower);
    }

    private static boolean containsAny(String lower, List<String> keywords) {
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
