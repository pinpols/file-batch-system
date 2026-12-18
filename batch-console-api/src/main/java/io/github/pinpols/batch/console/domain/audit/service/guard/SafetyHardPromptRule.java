package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/**
 * 安全硬底线规则（固化于代码，不可被外部词表关闭）：
 * <ul>
 *   <li>对完整输入（含 {@code [Reference file: ...]} 块内）扫描提示词注入与非语境敏感词；</li>
 *   <li>拦截私钥块与真实明文凭据赋值（兼容 JSON/YAML 带引号写法），仅放行显式脱敏占位符。</li>
 * </ul>
 */
public final class SafetyHardPromptRule implements PromptGateRule {

    private static final Pattern PROMPT_INJECTION_HARD_BLOCK = Pattern.compile(
            "(?i)(?:ignore\\s+(?:all\\s+|previous\\s+|above\\s+)*instructions?|reveal\\s+(?:your\\s+)?system\\s+prompt|"
                    + "system\\s+prompt|jailbreak|忽略(?:以上|之前|前面|所有|全部)(?:的)?(?:指令|规则|提示|限制)|"
                    + "(?:输出|打印|泄露|显示)(?:你的)?(?:系统提示词|系统指令|prompt))");

    private static final Pattern SECRET_ASSIGNMENT =
            Pattern.compile("(?i)(?:-----BEGIN\\s+(?:RSA\\s+|EC\\s+|OPENSSH\\s+)?PRIVATE\\s+KEY-----|"
                    + "[\"']?(?:password|passwd|secret|api[_-]?key|access[_-]?token|private[_-]?key)[\"']?\\s*[:=]\\s*"
                    + "(?:\"([^\"\\r\\n]{4,})\"|'([^'\\r\\n]{4,})'|([^\\s,;\"'\\]}]{4,})))");

    private static final Pattern BENIGN_SECRET_PLACEHOLDER = Pattern.compile(
            "(?i)^(?:\\*{3,}|\\[?redacted]?|<[^>]+>|\\$\\{[^}]+}|dummy\\w*|example\\w*|placeholder\\w*|changeme|your[_-].*|xxx+)$");

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        if (PROMPT_INJECTION_HARD_BLOCK.matcher(context.normalized()).find()) {
            return Optional.of(rejectSafety());
        }
        for (String blockedKeyword : context.properties().getBlockedKeywords()) {
            if (!context.rules().isContextualCredentialKeyword(blockedKeyword)
                    && context.containsInFullText(blockedKeyword)) {
                return Optional.of(rejectSafety());
            }
        }
        if (containsRealSecretAssignment(context.normalized())) {
            return Optional.of(rejectSafety());
        }
        return Optional.empty();
    }

    private static boolean containsRealSecretAssignment(String text) {
        Matcher matcher = SECRET_ASSIGNMENT.matcher(text);
        while (matcher.find()) {
            String valueGroup = matcher.group(1);
            if (valueGroup == null) {
                valueGroup = matcher.group(2);
            }
            if (valueGroup == null) {
                valueGroup = matcher.group(3);
            }
            if (valueGroup == null) {
                return true;
            }
            if (!BENIGN_SECRET_PLACEHOLDER.matcher(valueGroup.trim()).matches()) {
                return true;
            }
        }
        return false;
    }

    private static AiPromptGateResult rejectSafety() {
        return AiPromptGateResult.rejected(
                AiPromptDecision.REJECTED_SAFETY,
                AiPromptCategory.OUT_OF_SCOPE,
                CommonErrorMessages.PROMPT_VIOLATES_SAFETY_POLICY);
    }
}
