package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/** 离题负向拦截规则：拦截明确声明无关或夹带常见离题请求（如写诗、旅游攻略、天气）的提问。 */
public final class OffTopicPromptRule implements PromptGateRule {

    private static final Pattern EXPLICITLY_UNRELATED =
            Pattern.compile("(?:与|跟|和)(?:本|该|这个)?(?:批量调度|作业调度)(?:系统|平台)?(?:完全)?无关");

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        if (EXPLICITLY_UNRELATED.matcher(context.scopeText()).find()
                || context.rules().offTopicHint().matcher(context.scopeText()).find()) {
            return Optional.of(AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SCOPE,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_OUT_OF_SCOPE));
        }
        return Optional.empty();
    }
}
