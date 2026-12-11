package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonErrorMessages;
import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.enums.AiPromptDecision;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.support.AiPromptGateResult;

@Service
@RequiredArgsConstructor
public class ConsoleAiPromptGuard {

    private static final Pattern EXPLICITLY_UNRELATED =
            Pattern.compile("(?:与|跟|和)(?:本|该|这个)?(?:批量调度|作业调度)(?:系统|平台)?(?:完全)?无关");

    /** 前端拼接的文本附件片段，仅用于安全/长度审计，不作为领域相关性“背书”防止无关提问借附件绕过门禁。 */
    private static final Pattern REFERENCE_FILE_BLOCK =
            Pattern.compile("(?s)\\R*\\[Reference file:[^\\r\\n]*]\\R.*?\\R\\[/Reference file]");

    private static final Pattern FOLLOW_UP_PUNCTUATION = Pattern.compile("[.?!。？]$");
    private static final Set<String> CONTEXTUAL_FOLLOW_UP_ZH =
            Set.of("详细展开", "详细展开一下", "详细展开第一步怎么操作", "第一步怎么做", "第一步怎么操作", "下一步怎么做", "下一步怎么操作", "继续说明", "继续解释", "继续分析");
    private static final Set<String> CONTEXTUAL_FOLLOW_UP_EN =
            Set.of("please elaborate", "can you elaborate", "what is the next step", "what's the next step");

    private static final Set<String> SPECIFIC_DOMAIN_PHRASES = Set.of(
            "batch system",
            "batch platform",
            "batch scheduling",
            "批量系统",
            "批量平台",
            "作业失败",
            "工作流依赖",
            "工作流如何配置依赖",
            "kafka 积压",
            "服务状态和降级",
            "job instance",
            "job instances",
            "job_instance",
            "partition status",
            "workflow dag",
            "file import",
            "file imports",
            "file export",
            "file exports",
            "file governance",
            "worker lease",
            "worker heartbeat",
            "worker pool",
            "orchestrator",
            "outbox",
            "dead letter",
            "dead-letter",
            "tenant quota",
            "business calendar",
            "business date",
            "trigger schedule",
            "readiness defer",
            "misfire",
            "batch day",
            "batch-day",
            "作业实例",
            "任务实例",
            "分片状态",
            "工作流 dag",
            "文件导入",
            "文件导出",
            "文件治理",
            "worker 租约",
            "worker 心跳",
            "租户配额",
            "业务日历",
            "业务日期",
            "批量日",
            "批量调度",
            "触发器",
            "就绪延迟",
            "死信队列",
            "发布箱");

    private static final Set<String> GENERIC_DOMAIN_KEYWORDS = Set.of(
            "batch",
            "workflow",
            "job",
            "instance",
            "partition",
            "task",
            "file",
            "worker",
            "script",
            "dependency",
            "version",
            "release",
            "docker",
            "maven",
            "trivy",
            "console",
            "audit");

    private final ConsoleAiProperties properties;

    public AiPromptGateResult check(String prompt) {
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
        String lower = normalized.toLowerCase(Locale.ROOT);
        for (String blockedKeyword : properties.getBlockedKeywords()) {
            if (contains(normalized, lower, blockedKeyword)) {
                return AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SAFETY,
                        AiPromptCategory.OUT_OF_SCOPE,
                        CommonErrorMessages.PROMPT_VIOLATES_SAFETY_POLICY);
            }
        }
        String scopeText = stripReferenceFileBlocks(normalized);
        if (!EmptyValues.hasText(scopeText)) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SCOPE,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
        }
        String scopeLower = scopeText.toLowerCase(Locale.ROOT);
        if (EXPLICITLY_UNRELATED.matcher(scopeText).find()) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SCOPE,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
        }
        String matchedPhrase = SPECIFIC_DOMAIN_PHRASES.stream()
                .filter(phrase -> scopeLower.contains(phrase.toLowerCase(Locale.ROOT)))
                .findFirst()
                .orElse(null);
        if (matchedPhrase != null) { // empty-check: allow - Sonar 需识别匹配结果非空分支
            String categoryKeyword = properties.getDomainKeywords().stream()
                    .filter(keyword -> !GENERIC_DOMAIN_KEYWORDS.contains(keyword.toLowerCase(Locale.ROOT)))
                    .filter(keyword -> contains(scopeText, scopeLower, keyword))
                    .findFirst()
                    .orElse(matchedPhrase);
            AiPromptCategory resolvedCategory = resolveCategory(categoryKeyword);
            return AiPromptGateResult.approved(resolvedCategory, normalized);
        }
        return AiPromptGateResult.rejected(
                AiPromptDecision.REJECTED_SCOPE,
                AiPromptCategory.OUT_OF_SCOPE,
                CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
    }

    /** 续问只匹配完整正文，避免短句后追加其他话题或文本附件。 */
    public boolean isContextualFollowUp(String prompt) {
        String text = FOLLOW_UP_PUNCTUATION.matcher(prompt.trim()).replaceFirst("");
        String chineseText = text.startsWith("请") ? text.substring(1) : text;
        return CONTEXTUAL_FOLLOW_UP_ZH.contains(chineseText)
                || CONTEXTUAL_FOLLOW_UP_EN.contains(text.toLowerCase(Locale.ROOT));
    }

    private static String stripReferenceFileBlocks(String normalized) {
        if (!normalized.contains("[Reference file:")) {
            return normalized;
        }
        return REFERENCE_FILE_BLOCK.matcher(normalized).replaceAll("").trim();
    }

    private boolean contains(String normalized, String lower, String keyword) {
        if (!EmptyValues.hasText(keyword)) {
            return false;
        }
        String needle = keyword.toLowerCase(Locale.ROOT);
        return normalized.contains(keyword) || lower.contains(needle);
    }

    private AiPromptCategory resolveCategory(String keyword) {
        String normalized = keyword.toLowerCase(Locale.ROOT);
        boolean promptTargetsFileGovernance = normalized.contains("file")
                || normalized.contains("文件")
                || normalized.contains("archive")
                || normalized.contains("dispatch")
                || normalized.contains("reconcile")
                || normalized.contains("归档")
                || normalized.contains("重分发");
        if (promptTargetsFileGovernance) {
            return AiPromptCategory.FILE_GOVERNANCE;
        }
        boolean promptTargetsWorkflow = normalized.contains("workflow")
                || normalized.contains("dag")
                || normalized.contains("节点")
                || normalized.contains("工作流");
        if (promptTargetsWorkflow) {
            return AiPromptCategory.WORKFLOW;
        }
        boolean promptTargetsExecutionOperations = normalized.contains("worker")
                || normalized.contains("trigger")
                || normalized.contains("orchestrator")
                || normalized.contains("job")
                || normalized.contains("partition")
                || normalized.contains("task")
                || normalized.contains("调度")
                || normalized.contains("实例")
                || normalized.contains("分片");
        if (promptTargetsExecutionOperations) {
            return AiPromptCategory.PLATFORM;
        }
        return AiPromptCategory.OPERATIONS;
    }
}
