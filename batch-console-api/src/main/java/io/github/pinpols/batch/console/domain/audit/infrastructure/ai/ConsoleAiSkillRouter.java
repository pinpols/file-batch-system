package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.AiPromptCategory;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Console AI 领域技能（Skill）路由器：
 * <ul>
 *   <li>核心作答与绘图规范（{@code 00-core-response-protocol.md}）常驻注入，统一结构化版式、Mermaid 安全语法与站内直链映射；</li>
 *   <li>场景专项技能按提问关键词、页面路径与 Prompt 分类按需匹配（最多注入 2 个最相关 Skill），在提升专业度的同时严格控制 Token 开销。</li>
 * </ul>
 */
@Slf4j
@Component
public class ConsoleAiSkillRouter {

    private static final String CORE_PROTOCOL_RESOURCE = "ai-skills/00-core-response-protocol.md";
    private static final int MAX_SPECIALIZED_SKILLS = 2;

    private final Map<String, String> resourceCache = new ConcurrentHashMap<>();

    public enum SkillId {
        PLATFORM_USAGE_GUIDE(
                "ai-skills/skill-platform-usage-guide.md",
                List.of(
                        "怎么用",
                        "如何使用",
                        "如何配置",
                        "怎么配置",
                        "怎么建",
                        "新建",
                        "创建",
                        "接入",
                        "编排",
                        "设计器",
                        "触发器",
                        "工作日历",
                        "执行窗口",
                        "配置包",
                        "导出",
                        "审批",
                        "权限",
                        "演练",
                        "dry-run",
                        "dryrun",
                        "在哪",
                        "入口",
                        "操作步骤",
                        "使用指南",
                        "怎么开启",
                        "怎么停",
                        "启停",
                        "how to",
                        "configure",
                        "setup")),
        TRACE_TRIAGE(
                "ai-skills/skill-trace-triage.md",
                List.of(
                        "trace",
                        "traceid",
                        "trace_id",
                        "链路",
                        "文件未到",
                        "结果未确认",
                        "未确认",
                        "回报",
                        "收敛",
                        "到达",
                        "解析失败",
                        "哪个阶段")),
        BATCH_WINDOW_QUEUE(
                "ai-skills/skill-batch-window-queue.md",
                List.of(
                        "批次日",
                        "业务日",
                        "窗口",
                        "日历",
                        "跨日",
                        "队列",
                        "排队",
                        "并发",
                        "等待",
                        "卡住",
                        "卡点",
                        "日批",
                        "没跑完",
                        "未完成",
                        "调度暂停",
                        "waiting",
                        "ready",
                        "stuck",
                        "batchday",
                        "calendar")),
        JOB_FAILURE_RERUN(
                "ai-skills/skill-job-failure-rerun.md",
                List.of(
                        "失败",
                        "报错",
                        "错误码",
                        "异常",
                        "日志",
                        "分片",
                        "分区",
                        "重跑",
                        "重试",
                        "重放",
                        "死信",
                        "dlq",
                        "failed",
                        "failureclass",
                        "rerun",
                        "retry",
                        "partition",
                        "dead_letter")),
        ALERT_CAPACITY(
                "ai-skills/skill-alert-capacity.md",
                List.of(
                        "告警",
                        "alert",
                        "容量",
                        "负载",
                        "饱和",
                        "worker",
                        "集群",
                        "outbox",
                        "shedlock",
                        "租约",
                        "升级",
                        "分诊",
                        "变慢",
                        "sla",
                        "超时",
                        "失联",
                        "积压")),
        DQ_CONFIG_DRAFT(
                "ai-skills/skill-dq-config-draft.md",
                List.of("数据质量", "对账", "dq", "ruletype", "threshold", "规则草稿", "草稿", "导入", "预检", "模板", "sheet", "校验错误"));

        private final String resourcePath;
        private final List<String> keywords;

        SkillId(String resourcePath, List<String> keywords) {
            this.resourcePath = resourcePath;
            this.keywords = keywords;
        }

        public String resourcePath() {
            return resourcePath;
        }

        public List<String> keywords() {
            return keywords;
        }
    }

    public record SkillSelection(String coreProtocol, List<LoadedSkill> specializedSkills) {}

    public record LoadedSkill(SkillId id, String content) {}

    /** 根据提问文本、分类与可选上下文信息匹配本轮应注入的系统技能。 */
    public SkillSelection select(String prompt, AiPromptCategory category, String contextHint) {
        String core = loadResource(CORE_PROTOCOL_RESOURCE);
        String combined = buildMatchText(prompt, contextHint);
        Map<SkillId, Integer> scores = new EnumMap<>(SkillId.class);
        for (SkillId skill : SkillId.values()) {
            int score = scoreSkill(skill, combined, category);
            if (score > 0) {
                scores.put(skill, score);
            }
        }
        List<LoadedSkill> selected = scores.entrySet().stream()
                .sorted(Map.Entry.<SkillId, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(entry -> entry.getKey().ordinal()))
                .limit(MAX_SPECIALIZED_SKILLS)
                .map(entry -> new LoadedSkill(
                        entry.getKey(), loadResource(entry.getKey().resourcePath())))
                .filter(skill -> EmptyValues.hasText(skill.content()))
                .toList();
        return new SkillSelection(core, selected);
    }

    private static String buildMatchText(String prompt, String contextHint) {
        String p = prompt == null ? "" : prompt;
        String c = contextHint == null ? "" : contextHint;
        return (p + "\n" + c).toLowerCase(Locale.ROOT);
    }

    private static int scoreSkill(SkillId skill, String combinedLower, AiPromptCategory category) {
        int score = 0;
        for (String keyword : skill.keywords()) {
            if (combinedLower.contains(keyword)) {
                score += keyword.length() >= 4 ? 3 : 2;
            }
        }
        if (category != null) {
            score += categoryBonus(skill, category);
        }
        return score;
    }

    private static int categoryBonus(SkillId skill, AiPromptCategory category) {
        return switch (category) {
            case PLATFORM -> skill == SkillId.PLATFORM_USAGE_GUIDE ? 1 : 0;
            case FILE_GOVERNANCE ->
                skill == SkillId.TRACE_TRIAGE
                                || skill == SkillId.DQ_CONFIG_DRAFT
                                || skill == SkillId.PLATFORM_USAGE_GUIDE
                        ? 1
                        : 0;
            case WORKFLOW ->
                skill == SkillId.BATCH_WINDOW_QUEUE
                                || skill == SkillId.TRACE_TRIAGE
                                || skill == SkillId.PLATFORM_USAGE_GUIDE
                        ? 1
                        : 0;
            case OPERATIONS ->
                skill == SkillId.ALERT_CAPACITY
                                || skill == SkillId.BATCH_WINDOW_QUEUE
                                || skill == SkillId.JOB_FAILURE_RERUN
                        ? 1
                        : 0;
            default -> 0;
        };
    }

    private String loadResource(String path) {
        return resourceCache.computeIfAbsent(path, this::readClasspathUtf8);
    }

    private String readClasspathUtf8(String path) {
        ClassPathResource resource = new ClassPathResource(path);
        if (!resource.exists()) {
            log.warn("console AI skill resource not found: {}", path);
            return "";
        }
        try (InputStream input = resource.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException ex) {
            SwallowedExceptionLogger.info(ConsoleAiSkillRouter.class, "catch:read-skill-failed", ex);
            return "";
        }
    }

    /** 列出所有内置技能资源路径，供一致性单测校验资源完整性。 */
    public static List<String> allSkillResourcePaths() {
        List<String> paths = new ArrayList<>();
        paths.add(CORE_PROTOCOL_RESOURCE);
        for (SkillId skill : SkillId.values()) {
            paths.add(skill.resourcePath());
        }
        return List.copyOf(paths);
    }
}
