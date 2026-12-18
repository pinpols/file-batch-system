package io.github.pinpols.batch.console.domain.audit.service.guard;

import java.util.Locale;
import java.util.Optional;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

/** 领域词典正向匹配规则：基于外部化领域短语表做确定性命中并解析业务分类。 */
public final class LexicalDomainScopeRule implements PromptGateRule {

    @Override
    public Optional<AiPromptGateResult> evaluate(PromptGateContext context) {
        String matchedPhrase = context.rules().specificDomainPhrasesLower().stream()
                .filter(context.scopeLower()::contains)
                .findFirst()
                .orElse(null);
        if (matchedPhrase == null) {
            return Optional.empty();
        }
        String categoryKeyword = context.properties().getDomainKeywords().stream()
                .filter(keyword -> !context.rules().genericDomainKeywords().contains(keyword.toLowerCase(Locale.ROOT)))
                .filter(context::containsInScopeText)
                .findFirst()
                .orElse(matchedPhrase);
        AiPromptCategory category = resolveCategory(categoryKeyword);
        AiPromptGateResult approved = AiPromptGateResult.approved(category, context.normalized());
        return Optional.of(approved);
    }

    private static AiPromptCategory resolveCategory(String keyword) {
        String normalized = keyword.toLowerCase(Locale.ROOT);
        boolean targetsFileGovernance = normalized.contains("file")
                || normalized.contains("文件")
                || normalized.contains("archive")
                || normalized.contains("dispatch")
                || normalized.contains("reconcile")
                || normalized.contains("归档")
                || normalized.contains("重分发");
        if (targetsFileGovernance) {
            return AiPromptCategory.FILE_GOVERNANCE;
        }
        boolean targetsWorkflow = normalized.contains("workflow")
                || normalized.contains("dag")
                || normalized.contains("节点")
                || normalized.contains("工作流");
        if (targetsWorkflow) {
            return AiPromptCategory.WORKFLOW;
        }
        boolean targetsExecutionOperations = normalized.contains("worker")
                || normalized.contains("trigger")
                || normalized.contains("orchestrator")
                || normalized.contains("job")
                || normalized.contains("partition")
                || normalized.contains("task")
                || normalized.contains("调度")
                || normalized.contains("实例")
                || normalized.contains("分片");
        if (targetsExecutionOperations) {
            return AiPromptCategory.PLATFORM;
        }
        return AiPromptCategory.OPERATIONS;
    }
}
