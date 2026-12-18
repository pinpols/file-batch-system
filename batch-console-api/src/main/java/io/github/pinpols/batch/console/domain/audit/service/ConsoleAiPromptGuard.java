package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.service.guard.BoundObjectContextPromptRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.ConsoleAiFollowUpMatcher;
import io.github.pinpols.batch.console.domain.audit.service.guard.ConsoleAiGuardRuleSet;
import io.github.pinpols.batch.console.domain.audit.service.guard.CredentialGuidancePromptRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.LexicalDomainScopeRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.OffTopicPromptRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.PromptGateContext;
import io.github.pinpols.batch.console.domain.audit.service.guard.PromptGateRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.SafetyHardPromptRule;
import io.github.pinpols.batch.console.domain.audit.service.guard.SemanticScopePromptRule;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/**
 * Console AI 提示词准入守卫（责任链编排）：
 * <ol>
 *   <li>开关与长度硬校验；</li>
 *   <li>{@link SafetyHardPromptRule} — 硬注入、非语境敏感词与明文凭据赋值拦截；</li>
 *   <li>{@link CredentialGuidancePromptRule} — 凭据运维/报错咨询与明文索取分流；</li>
 *   <li>{@link OffTopicPromptRule} — 离题负向拦截；</li>
 *   <li>{@link LexicalDomainScopeRule} — 外部化词表确定性领域匹配；</li>
 *   <li>{@link BoundObjectContextPromptRule} — 服务端已核验运行态对象的口语化排障放行；</li>
 *   <li>{@link SemanticScopePromptRule} — 可选语义路由兜底（复用现有 EmbeddingModel）。</li>
 * </ol>
 */
@Service
public class ConsoleAiPromptGuard {

    /** 前端拼接的文本附件片段，领域判定仅针对用户正文，避免附件日志夹带领域词绕过范围校验。 */
    private static final Pattern REFERENCE_FILE_BLOCK =
            Pattern.compile("(?s)\\R*\\[Reference file:[^\\r\\n]*]\\R.*?\\R\\[/Reference file]");

    private final ConsoleAiProperties properties;
    private final ConsoleAiGuardRuleSet ruleSet;
    private final ConsoleAiFollowUpMatcher followUpMatcher;
    private final List<PromptGateRule> rules;

    public ConsoleAiPromptGuard(ConsoleAiProperties properties) {
        this(properties, (ConsoleAiSemanticScopeMatcher) null);
    }

    public ConsoleAiPromptGuard(ConsoleAiProperties properties, ConsoleAiSemanticScopeMatcher semanticScopeMatcher) {
        this(properties, ConsoleAiGuardRuleSet.defaultRuleSet(), () -> semanticScopeMatcher);
    }

    @Autowired
    public ConsoleAiPromptGuard(
            ConsoleAiProperties properties, ObjectProvider<ConsoleAiSemanticScopeMatcher> semanticMatcherProvider) {
        this(
                properties,
                ConsoleAiGuardRuleSet.defaultRuleSet(),
                semanticMatcherProvider == null ? () -> null : semanticMatcherProvider::getIfAvailable);
    }

    private ConsoleAiPromptGuard(
            ConsoleAiProperties properties,
            ConsoleAiGuardRuleSet ruleSet,
            Supplier<ConsoleAiSemanticScopeMatcher> semanticMatcherSupplier) {
        this.properties = properties;
        this.ruleSet = ruleSet;
        this.followUpMatcher = new ConsoleAiFollowUpMatcher(ruleSet);
        this.rules = List.of(
                new SafetyHardPromptRule(),
                new CredentialGuidancePromptRule(),
                new OffTopicPromptRule(),
                new LexicalDomainScopeRule(),
                new BoundObjectContextPromptRule(),
                new SemanticScopePromptRule(semanticMatcherSupplier));
    }

    public AiPromptGateResult check(String prompt) {
        return check(prompt, false);
    }

    /**
     * 校验用户提示词的开关、长度、安全底线与领域范围。
     *
     * @param hasBoundObjectContext 已绑定经服务端租户核验的运行态对象（WORKFLOW_RUN / JOB_INSTANCE / DEAD_LETTER）时为 true。
     */
    public AiPromptGateResult check(String prompt, boolean hasBoundObjectContext) {
        if (!properties.isEnabled()) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_DISABLED,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.AI_ASSISTANT_DISABLED);
        }
        if (!EmptyValues.hasText(prompt)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.prompt.required");
        }
        if (prompt.length() > properties.getMaxPromptLength()) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.prompt.too_long");
        }
        String normalized = prompt.trim();
        String scopeText = stripReferenceFileBlocks(normalized);
        if (!EmptyValues.hasText(scopeText)) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SCOPE,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
        }
        PromptGateContext context = new PromptGateContext(
                normalized,
                normalized.toLowerCase(Locale.ROOT),
                scopeText,
                scopeText.toLowerCase(Locale.ROOT),
                hasBoundObjectContext,
                properties,
                ruleSet);
        for (PromptGateRule rule : rules) {
            Optional<AiPromptGateResult> decision = rule.evaluate(context);
            if (decision.isPresent()) {
                return decision.get();
            }
        }
        return AiPromptGateResult.rejected(
                AiPromptDecision.REJECTED_SCOPE,
                AiPromptCategory.OUT_OF_SCOPE,
                CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
    }

    /** 续问只匹配短句上下文追问，拒绝夹带无关话题或文本附件的借道请求。 */
    public boolean isContextualFollowUp(String prompt) {
        return followUpMatcher.isContextualFollowUp(prompt);
    }

    private static String stripReferenceFileBlocks(String normalized) {
        if (!normalized.contains("[Reference file:")) {
            return normalized;
        }
        return REFERENCE_FILE_BLOCK.matcher(normalized).replaceAll("").trim();
    }
}
