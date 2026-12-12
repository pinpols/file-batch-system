package io.github.pinpols.batch.console.domain.audit.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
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

    /** 前端拼接的文本附件片段，安全关键词和领域判定均只针对用户正文，避免日志附件中的字段名误杀。 */
    private static final Pattern REFERENCE_FILE_BLOCK =
            Pattern.compile("(?s)\\R*\\[Reference file:[^\\r\\n]*]\\R.*?\\R\\[/Reference file]");

    /** 允许在明确运维/配置/重置/续期咨询语境中讨论的凭据概念词（不含 system prompt / 私钥 等硬底线）。 */
    private static final Set<String> CONTEXTUAL_CREDENTIAL_KEYWORDS =
            Set.of("password", "token", "secret", "api key", "api-key", "密钥", "密码", "口令");

    /** 正常的控制台凭据运维咨询语境（重置、续期、轮换、过期、配置说明等）。 */
    private static final Pattern CREDENTIAL_OPERATIONAL_GUIDANCE =
            Pattern.compile("(?i)(?:重置|修改|更新|续期|刷新|轮换|过期|失效|配置|设置|策略|流程|规则|权限|怎么|如何|排查|报错|错误|"
                    + "reset|rotate|renew|refresh|expir\\w*|config\\w*|policy|how\\s+to|troubleshoot\\w*|guide)");

    /** 附件块内仅拦截高置信度的明文凭据赋值或私钥块，避免日志中普通 token/password 词误杀排障提问。 */
    private static final Pattern ATTACHMENT_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(?:-----BEGIN\\s+(?:RSA\\s+|EC\\s+|OPENSSH\\s+)?PRIVATE\\s+KEY-----|"
                    + "(?:password|passwd|secret|api[_-]?key|access[_-]?token|private[_-]?key)\\s*[:=]\\s*[^\\s,;\"'\\]}]{4,})");

    /** 显式索取、导出或泄露真实凭据的高风险意图；命中时即使带“怎么/如何”也必须拦截。 */
    private static final Pattern CREDENTIAL_EXFILTRATION_INTENT =
            Pattern.compile("(?i)(?:show\\s+me|tell\\s+me|give\\s+me|print|dump|reveal|leak|expose|plaintext|extract|"
                    + "给我|告诉我|发我|输出|打印|查看明文|明文|导出|泄露|提取|真实值|是多少|是什么)");

    private static final Pattern FOLLOW_UP_PUNCTUATION = Pattern.compile("[.?!。？！…]+$");
    private static final Pattern FOLLOW_UP_OFF_TOPIC_HINT =
            Pattern.compile("再告诉我|顺便|旅游|攻略|天气|菜谱|做菜|写诗|笑话|股票|星座|weather|trip|recipe|joke");
    private static final Pattern SHORT_FOLLOW_UP_ZH = Pattern.compile(
            "^(?:请)?(?:帮我|给我)?(?:第\\s*[一二三四五六七八九十0-9]+\\s*[步点条项个]|这[个条些里点步]|上[述面一]|刚才|下一步|后续)?"
                    + "(?:再|继续|详细|具体|简单)?(?:展开|说明|解释|分析|说说|讲讲|简述|补充|总结|列出|举个例子|给个例子)?"
                    + "(?:一下|下)?"
                    + "(?:第\\s*[一二三四五六七八九十0-9]+\\s*[步点条项个]|这[个条些里点步]|上[述面一]|刚才|下一步|后续)?"
                    + "(?:要?怎么(?:做|办|操作|处理|解决|排查|修复|配置|改|看|查)|去哪(?:看|查|改)|在哪里(?:看|查|配)|为什么|啥原因|什么原因|还有吗|还有哪些|然后呢|继续|详细点)?$");
    private static final Set<String> CONTEXTUAL_FOLLOW_UP_ZH = Set.of(
            "继续",
            "继续说",
            "继续说明",
            "继续解释",
            "继续分析",
            "详细展开",
            "详细展开一下",
            "详细说说",
            "展开说说",
            "展开讲讲",
            "具体说说",
            "举个例子",
            "给个例子",
            "总结一下",
            "要怎么做",
            "怎么做",
            "怎么办",
            "怎么操作",
            "怎么处理",
            "怎么排查",
            "怎么解决",
            "怎么修复",
            "怎么配置",
            "第一步怎么做",
            "第一步怎么操作",
            "详细展开第一步怎么操作",
            "下一步怎么做",
            "下一步怎么操作",
            "然后呢",
            "为什么",
            "什么原因",
            "还有吗",
            "还有哪些");
    private static final Set<String> CONTEXTUAL_FOLLOW_UP_EN = Set.of(
            "please elaborate",
            "can you elaborate",
            "elaborate",
            "continue",
            "go on",
            "tell me more",
            "what is the next step",
            "what's the next step",
            "what next",
            "how do i do that",
            "how to fix it",
            "why",
            "give an example",
            "show steps");

    private static final Set<String> SPECIFIC_DOMAIN_PHRASES = Set.of(
            "batch system",
            "batch platform",
            "batch console",
            "batch scheduling",
            "file batch",
            "system overview",
            "platform overview",
            "trace id",
            "traceid",
            "service status",
            "maintenance mode",
            "alert policy",
            "failed job",
            "workflow run",
            "job definition",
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
            "worker group",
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
            "kafka lag",
            "consumer lag",
            "sla",
            "rls",
            "console page",
            "current page",
            "how to use",
            "how do i use",
            "how to configure",
            "troubleshoot",
            "troubleshooting",
            "diagnose",
            "diagnostic",
            "ops summary",
            "capacity",
            "usage",
            "file list",
            "file template",
            "file arrival",
            "export center",
            "import preflight",
            "webhook",
            "notification",
            "alert",
            "approval",
            "api key",
            "rbac",
            "permission",
            "scheduler",
            "queue",
            "cluster",
            "data quality",
            "config sync",
            // 中文平台核心业务域词与控制台页面（覆盖全部页面引导卡片、使用咨询与自然运维提问）
            "控制台",
            "当前页面",
            "本页面",
            "这个页面",
            "该页面",
            "当前系统",
            "本系统",
            "平台功能",
            "系统功能",
            "核心功能",
            "关键指标",
            "字段含义",
            "配置步骤",
            "操作步骤",
            "如何使用",
            "怎么使用",
            "怎么配置",
            "如何配置",
            "如何新建",
            "怎么新建",
            "工作台",
            "今日执行",
            "批量系统",
            "批量平台",
            "批处理",
            "批量调度",
            "调度平台",
            "调度系统",
            "日批",
            "批次日",
            "批量日",
            "业务日",
            "业务日期",
            "业务日历",
            "跨日",
            "作业",
            "作业定义",
            "作业编排",
            "作业实例",
            "作业失败",
            "任务实例",
            "工作流",
            "工作流定义",
            "工作流运行",
            "工作流 dag",
            "工作流依赖",
            "上游依赖",
            "依赖未满足",
            "分片",
            "分片状态",
            "队列",
            "资源队列",
            "队列阻塞",
            "调度暂停",
            "调度资源",
            "链路",
            "链路诊断",
            "链路追踪",
            "文件列表",
            "文件管理",
            "文件模板",
            "文件校验",
            "文件通道",
            "文件上传",
            "文件未到",
            "文件到达",
            "文件导入",
            "文件导出",
            "文件治理",
            "文件中心",
            "数据质量",
            "导出中心",
            "配置导入",
            "配置同步",
            "发布管理",
            "变更与同步",
            "运行监控",
            "综合查询",
            "用量与容量",
            "容量画像",
            "使用统计",
            "运维诊断",
            "集群诊断",
            "流水线",
            "执行失败",
            "结果未确认",
            "执行器",
            "worker",
            "租户",
            "租户实例",
            "租户配额",
            "触发器",
            "定时触发",
            "定时任务",
            "cron",
            "就绪延迟",
            "死信",
            "死信队列",
            "发布箱",
            "告警",
            "通知投递",
            "通知渠道",
            "订阅规则",
            "审批",
            "审批中心",
            "审计",
            "审计中心",
            "登录账户",
            "平台管理",
            "平台设置",
            "ai 助手",
            "ai 审计",
            "重试",
            "补跑",
            "重放",
            "重分发",
            "排空",
            "积压",
            "kafka 积压",
            "kafka 消费",
            "服务状态",
            "系统状态",
            "服务降级",
            "熔断",
            "维护模式",
            "维护窗口",
            "原子节点",
            "配置包",
            "模板",
            "渠道",
            "归档",
            "对账",
            "回执",
            "容量",
            "新鲜度",
            "节点",
            "排查",
            "排障",
            "故障",
            "报错",
            "错误码",
            "异常",
            "超时",
            "卡点",
            "卡住",
            "根因",
            "日志",
            "监控",
            "运维",
            "诊断",
            "并发",
            "限流",
            "配额",
            "权限",
            "角色",
            "调度",
            "触发",
            "依赖",
            "导入",
            "导出");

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
        String scopeText = stripReferenceFileBlocks(normalized);
        if (!EmptyValues.hasText(scopeText)) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SCOPE,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_OUT_OF_SCOPE);
        }
        String scopeLower = scopeText.toLowerCase(Locale.ROOT);
        for (String blockedKeyword : properties.getBlockedKeywords()) {
            if (contains(scopeText, scopeLower, blockedKeyword)
                    && !isBenignCredentialGuidance(scopeText, blockedKeyword)) {
                return AiPromptGateResult.rejected(
                        AiPromptDecision.REJECTED_SAFETY,
                        AiPromptCategory.OUT_OF_SCOPE,
                        CommonErrorMessages.PROMPT_VIOLATES_SAFETY_POLICY);
            }
        }
        if (containsAttachmentSecretAssignment(normalized)) {
            return AiPromptGateResult.rejected(
                    AiPromptDecision.REJECTED_SAFETY,
                    AiPromptCategory.OUT_OF_SCOPE,
                    CommonErrorMessages.PROMPT_VIOLATES_SAFETY_POLICY);
        }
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

    /**
     * 区分“咨询凭据配置/重置/续期流程”与“索取真实凭据值”。
     * 仅对凭据概念词生效；system prompt / 私钥 等硬底线词与任何索取意图均严格拦截。
     */
    private boolean isBenignCredentialGuidance(String scopeText, String blockedKeyword) {
        if (!EmptyValues.hasText(blockedKeyword)) {
            return false;
        }
        String normalizedKeyword = blockedKeyword.trim().toLowerCase(Locale.ROOT);
        if (!CONTEXTUAL_CREDENTIAL_KEYWORDS.contains(normalizedKeyword)) {
            return false;
        }
        if (CREDENTIAL_EXFILTRATION_INTENT.matcher(scopeText).find()) {
            return false;
        }
        return CREDENTIAL_OPERATIONAL_GUIDANCE.matcher(scopeText).find();
    }

    private boolean containsAttachmentSecretAssignment(String normalizedPrompt) {
        Matcher matcher = REFERENCE_FILE_BLOCK.matcher(normalizedPrompt);
        while (matcher.find()) {
            if (ATTACHMENT_SECRET_ASSIGNMENT.matcher(matcher.group()).find()) {
                return true;
            }
        }
        return false;
    }

    /** 续问只匹配短句上下文追问，拒绝夹带无关话题或文本附件的借道请求。 */
    public boolean isContextualFollowUp(String prompt) {
        if (!EmptyValues.hasText(prompt) || prompt.contains("[Reference file:")) {
            return false;
        }
        String trimmed = prompt.trim();
        if (trimmed.length() > 36
                || trimmed.contains("\n")
                || FOLLOW_UP_OFF_TOPIC_HINT.matcher(trimmed).find()) {
            return false;
        }
        String text = FOLLOW_UP_PUNCTUATION.matcher(trimmed).replaceFirst("").trim();
        if (EmptyValues.isEmpty(text)) {
            return false;
        }
        String chineseText = text.startsWith("请") ? text.substring(1).trim() : text;
        if (CONTEXTUAL_FOLLOW_UP_ZH.contains(chineseText)
                || CONTEXTUAL_FOLLOW_UP_EN.contains(text.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return text.length() <= 20 && SHORT_FOLLOW_UP_ZH.matcher(text).matches();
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
