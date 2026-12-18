package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Optional;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/**
 * 凭据语境分流规则：区分“咨询凭据配置/重置/续期/401 报错排查”与“索取真实凭据值”。
 */
public final class CredentialGuidancePromptRule implements PromptGateRule {

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        for (String blockedKeyword : context.properties().getBlockedKeywords()) {
            if (context.rules().isContextualCredentialKeyword(blockedKeyword)
                    && context.containsInScopeText(blockedKeyword)
                    && !isBenignCredentialGuidance(context)) {
                return Optional.of(AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SAFETY,
                        AiPromptCategory.OUT_OF_SCOPE,
                        CommonErrorMessages.PROMPT_VIOLATES_SAFETY_POLICY));
            }
        }
        return Optional.empty();
    }

    private static boolean isBenignCredentialGuidance(PromptGateContext context) {
        if (context.rules()
                .credentialExfiltrationIntent()
                .matcher(context.scopeText())
                .find()) {
            return false;
        }
        return context.rules()
                .credentialOperationalGuidance()
                .matcher(context.scopeText())
                .find();
    }
}
