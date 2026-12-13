package io.github.pinpols.batch.console.domain.audit.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Console AI 检索路由与整轮输入/工具输出预算裁剪策略（纯 Java，无框架依赖）。
 *
 * <p>核心职责：
 * <ol>
 *   <li>按场景判断是否跳过 RAG 知识/向量检索，确保寒暄确认、已绑定实时对象快照的纯实时态查询、
 *       以及明确列表查询场景下零向量出站请求；</li>
 *   <li>按优先级确定性裁剪整轮用户输入（保底保留当前提问与对象快照，优先截断超长历史轮次与上下文），
 *       绝不抛错阻断会话；</li>
 *   <li>为只读工具返回摘要施加统一字符上限，超限时确定性截断并追加可识别标记。</li>
 * </ol>
 */
public final class ConsoleAiRetrievalPolicy {

    public static final String SKIP_BLANK_PROMPT = "BLANK_PROMPT";
    public static final String SKIP_SHORT_SMALL_TALK = "SHORT_SMALL_TALK";
    public static final String SKIP_LIVE_OBJECT_STATUS_ONLY = "LIVE_OBJECT_STATUS_ONLY";
    public static final String SKIP_LIVE_LIST_QUERY_ONLY = "LIVE_LIST_QUERY_ONLY";

    public static final String TOOL_OUTPUT_TRUNCATED_MARKER = "[已按单次工具输出预算裁剪]";
    public static final String TURN_INPUT_TRUNCATED_MARKER = "[已按整轮输入预算裁剪]";

    /** 仅显式寒暄/确认词才跳过检索，避免误伤 "SLA是什么" 等短业务概念提问。 */
    private static final Set<String> EXPLICIT_SMALL_TALK_PHRASES = Set.of(
            "你好",
            "您好",
            "嗨",
            "在吗",
            "谢谢",
            "感谢",
            "多谢",
            "好的",
            "好",
            "好的收到",
            "收到",
            "明白",
            "明白了",
            "了解",
            "知道了",
            "赞",
            "再见",
            "拜拜",
            "hi",
            "hello",
            "hey",
            "ok",
            "okay",
            "thanks",
            "thank you",
            "thx",
            "got it",
            "bye");

    private static final Pattern SMALL_TALK_STRIP_PATTERN = Pattern.compile("[\\s!！。.,，~～]+");

    private static final Pattern ERROR_CODE_PATTERN = Pattern.compile(
            "(?:^|[^A-Za-z0-9_])(?:[A-Z][A-Z0-9]{1,12}_[A-Z0-9_]{2,}|ERR[-_]?\\d{2,})(?:$|[^A-Za-z0-9_])");
    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile(
            "(?:^|[^a-z0-9_])(?:batch|console|file|job|workflow|trigger|outbox|alert|audit|dq)_[a-z0-9_]+");

    private static final List<String> KNOWLEDGE_OR_TROUBLESHOOTING_KEYWORDS = List.of(
            "为什么",
            "为何",
            "原因",
            "根因",
            "怎么",
            "如何",
            "怎样",
            "什么是",
            "是什么",
            "是什么意思",
            "在哪",
            "在哪里",
            "规则",
            "规范",
            "概念",
            "含义",
            "定义",
            "区别",
            "原理",
            "机制",
            "排查",
            "诊断",
            "文档",
            "设计",
            "架构",
            "状态机",
            "错误码",
            "草稿",
            "对账",
            "dq",
            "data quality",
            "ruletype",
            "threshold",
            "重试",
            "重跑",
            "死信",
            "outbox",
            "shedlock",
            "dry-run",
            "dryrun",
            "why",
            "how to",
            "how do",
            "how can",
            "what is",
            "where to",
            "configure",
            "config",
            "rule",
            "concept",
            "troubleshoot",
            "diagnos",
            "root cause",
            "explain",
            "document",
            "design",
            "schema",
            "error code",
            "meaning",
            "draft");

    private static final List<String> LIVE_OBJECT_STATE_KEYWORDS = List.of(
            "状态",
            "日志",
            "告警",
            "列表",
            "进度",
            "详情",
            "快照",
            "结果",
            "当前",
            "最新",
            "实时",
            "status",
            "log",
            "alert",
            "progress",
            "detail",
            "snapshot",
            "list",
            "latest",
            "current");

    private static final List<String> LIVE_LIST_EXPLICIT_PHRASES = List.of(
            "近期失败",
            "最近失败",
            "最近的失败",
            "近期有哪些失败",
            "最近有哪些失败",
            "recent failed",
            "recent failures",
            "未决告警",
            "当前告警",
            "当前有哪些告警",
            "现在有哪些告警",
            "近期告警",
            "最近告警",
            "告警列表",
            "open alerts",
            "recent alerts",
            "队列快照",
            "队列水位",
            "批次日快照",
            "排队情况",
            "queue snapshot",
            "batch day snapshot");

    private static final List<String> LIST_VERB_KEYWORDS = List.of("列出", "列一下", "展示", "list");

    private ConsoleAiRetrievalPolicy() {}

    /** 按提问内容与是否已绑定对象级实态快照决定是否执行知识/向量检索。 */
    public static RetrievalDecision decide(String prompt, boolean hasResolvedObjectSnapshot) {
        if (EmptyValues.isBlank(prompt)) {
            return RetrievalDecision.skip(SKIP_BLANK_PROMPT);
        }
        String trimmed = prompt.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean hasTechnicalIdentifier = hasErrorCodeOrTableName(trimmed);
        boolean hasKnowledgeIntent = containsAny(lower, KNOWLEDGE_OR_TROUBLESHOOTING_KEYWORDS);

        if (isExplicitSmallTalk(lower)) {
            return RetrievalDecision.skip(SKIP_SHORT_SMALL_TALK);
        }
        if (hasTechnicalIdentifier || hasKnowledgeIntent) {
            return RetrievalDecision.retrieve();
        }
        if (hasResolvedObjectSnapshot && containsAny(lower, LIVE_OBJECT_STATE_KEYWORDS)) {
            return RetrievalDecision.skip(SKIP_LIVE_OBJECT_STATUS_ONLY);
        }
        if (isPureLiveListQuery(lower)) {
            return RetrievalDecision.skip(SKIP_LIVE_LIST_QUERY_ONLY);
        }
        return RetrievalDecision.retrieve();
    }

    /**
     * 按优先级确定性裁剪整轮用户输入，使其不超过 {@code maxTurnInputChars}。
     *
     * <p>优先级：当前提问与已授权对象快照 > 基础元数据头 > 额外上下文 JSON > 近期历史轮次（先丢最旧轮次）。
     */
    public static TurnInputBudgetResult enforceTurnInputBudget(TurnInputSections sections, int maxTurnInputChars) {
        int budget = Math.max(maxTurnInputChars, 1);
        String header = safeString(sections == null ? null : sections.headerSection());
        String contextJson = safeString(sections == null ? null : sections.contextJson());
        String objectSnapshot = safeString(sections == null ? null : sections.objectSnapshot());
        List<HistoryTurn> historyTurns =
                sections == null || EmptyValues.isEmpty(sections.historyTurns()) ? List.of() : sections.historyTurns();
        String currentPrompt = safeString(sections == null ? null : sections.currentPrompt());

        String fullPayload = assemblePayload(header, contextJson, objectSnapshot, historyTurns, currentPrompt, false);
        if (fullPayload.length() <= budget) {
            return new TurnInputBudgetResult(fullPayload, false);
        }

        String questionBlock = formatQuestionBlock(currentPrompt);
        String noticeBlock = formatBudgetNoticeBlock();
        String snapshotBlock = EmptyValues.hasText(objectSnapshot) ? formatSnapshotBlock(objectSnapshot) : "";
        int contextOverhead = "[context]\n\n".length();

        int fixedLength = header.length()
                + contextOverhead
                + snapshotBlock.length()
                + noticeBlock.length()
                + questionBlock.length();
        if (fixedLength >= budget) {
            boolean promptTruncated = questionBlock.length() > budget;
            String emergencyPayload =
                    buildEmergencyBoundedPayload(header, snapshotBlock, noticeBlock, questionBlock, budget);
            return new TurnInputBudgetResult(emergencyPayload, true, promptTruncated);
        }

        int remaining = budget - fixedLength;
        int maxContextAllowance = Math.min(contextJson.length(), remaining);
        String boundedContext = contextJson.substring(0, maxContextAllowance);
        remaining -= boundedContext.length();

        List<HistoryTurn> keptHistory = selectRecentHistoryWithinBudget(historyTurns, remaining);
        String boundedPayload =
                assemblePayload(header, boundedContext, objectSnapshot, keptHistory, currentPrompt, true);
        if (boundedPayload.length() > budget) {
            boundedPayload = boundedPayload.substring(0, budget);
        }
        return new TurnInputBudgetResult(boundedPayload, true);
    }

    /** 为单次工具调用返回文本施加字符上限，超限时确定性截断并追加裁剪标记。 */
    public static String boundToolSummary(String rawOutput, int maxToolOutputChars) {
        if (rawOutput == null) {
            return "";
        }
        int limit = Math.max(maxToolOutputChars, 1);
        if (rawOutput.length() <= limit) {
            return rawOutput;
        }
        String suffix = "\n" + TOOL_OUTPUT_TRUNCATED_MARKER;
        if (limit <= suffix.length()) {
            if (limit <= TOOL_OUTPUT_TRUNCATED_MARKER.length()) {
                return TOOL_OUTPUT_TRUNCATED_MARKER.substring(0, limit);
            }
            return TOOL_OUTPUT_TRUNCATED_MARKER;
        }
        int prefixLength = limit - suffix.length();
        String prefix = rawOutput.substring(0, prefixLength).stripTrailing();
        return prefix + suffix;
    }

    private static List<HistoryTurn> selectRecentHistoryWithinBudget(
            List<HistoryTurn> historyTurns, int remainingBudget) {
        if (EmptyValues.isEmpty(historyTurns) || remainingBudget <= 0) {
            return List.of();
        }
        List<HistoryTurn> reversed = new ArrayList<>();
        int used = 0;
        for (int i = historyTurns.size() - 1; i >= 0; i--) {
            HistoryTurn turn = historyTurns.get(i);
            String rendered = formatHistoryTurn(turn);
            if (used + rendered.length() > remainingBudget) {
                break;
            }
            reversed.add(turn);
            used += rendered.length();
        }
        Collections.reverse(reversed);
        return reversed;
    }

    private static String buildEmergencyBoundedPayload(
            String header, String snapshotBlock, String noticeBlock, String questionBlock, int budget) {
        if (questionBlock.length() >= budget) {
            return questionBlock.substring(0, budget);
        }
        StringBuilder out = new StringBuilder(budget);
        int remainingForPrefix = budget - questionBlock.length();
        if (noticeBlock.length() <= remainingForPrefix) {
            remainingForPrefix -= noticeBlock.length();
        } else {
            noticeBlock = "";
        }
        if (EmptyValues.hasText(snapshotBlock) && remainingForPrefix > 0) {
            int snapshotLen = Math.min(snapshotBlock.length(), remainingForPrefix);
            out.append(snapshotBlock, 0, snapshotLen);
            remainingForPrefix -= snapshotLen;
        }
        if (EmptyValues.hasText(header) && remainingForPrefix > 0) {
            int headerLen = Math.min(header.length(), remainingForPrefix);
            out.insert(0, header, 0, headerLen);
        }
        out.append(noticeBlock).append(questionBlock);
        return out.length() <= budget ? out.toString() : out.substring(0, budget);
    }

    private static String assemblePayload(
            String header,
            String contextJson,
            String objectSnapshot,
            List<HistoryTurn> historyTurns,
            String currentPrompt,
            boolean includeBudgetNotice) {
        StringBuilder builder = new StringBuilder();
        builder.append(header);
        builder.append("[context]\n").append(contextJson).append('\n');
        if (EmptyValues.hasText(objectSnapshot)) {
            builder.append(formatSnapshotBlock(objectSnapshot));
        }
        for (HistoryTurn turn : historyTurns) {
            builder.append(formatHistoryTurn(turn));
        }
        if (includeBudgetNotice) {
            builder.append(formatBudgetNoticeBlock());
        }
        builder.append(formatQuestionBlock(currentPrompt));
        return builder.toString();
    }

    private static String formatSnapshotBlock(String objectSnapshot) {
        return "[authorized_object_snapshot]\n" + objectSnapshot + '\n';
    }

    private static String formatHistoryTurn(HistoryTurn turn) {
        String question = safeString(turn == null ? null : turn.question());
        String answer = safeString(turn == null ? null : turn.answer());
        return "[previousQuestion]\n" + question + "\n[previousAnswer]\n" + answer + '\n';
    }

    private static String formatBudgetNoticeBlock() {
        return "[budget_notice]\n" + TURN_INPUT_TRUNCATED_MARKER + '\n';
    }

    private static String formatQuestionBlock(String currentPrompt) {
        return "[question]\n" + currentPrompt;
    }

    private static boolean isPureLiveListQuery(String lower) {
        if (containsAny(lower, LIVE_LIST_EXPLICIT_PHRASES)) {
            return true;
        }
        boolean hasListVerb = containsAny(lower, LIST_VERB_KEYWORDS);
        boolean hasLiveTarget = lower.contains("失败")
                || lower.contains("告警")
                || lower.contains("队列")
                || lower.contains("failed")
                || lower.contains("alert")
                || lower.contains("queue");
        return hasListVerb && hasLiveTarget;
    }

    private static boolean hasErrorCodeOrTableName(String raw) {
        boolean matchesErrorCode = ERROR_CODE_PATTERN.matcher(raw).find();
        if (matchesErrorCode) {
            return true;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return TABLE_NAME_PATTERN.matcher(lower).find();
    }

    private static boolean isExplicitSmallTalk(String lower) {
        if (lower.indexOf('?') >= 0 || lower.indexOf('？') >= 0) {
            return false;
        }
        String normalized = SMALL_TALK_STRIP_PATTERN.matcher(lower).replaceAll("");
        return EXPLICIT_SMALL_TALK_PHRASES.contains(normalized) || EXPLICIT_SMALL_TALK_PHRASES.contains(lower);
    }

    private static boolean containsAny(String lower, List<String> keywords) {
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String safeString(String value) {
        return value == null ? "" : value;
    }

    /** 检索路由决策结果。 */
    public record RetrievalDecision(boolean shouldRetrieve, String reason) {

        public static RetrievalDecision retrieve() {
            return new RetrievalDecision(true, "RETRIEVE");
        }

        public static RetrievalDecision skip(String reason) {
            return new RetrievalDecision(false, reason);
        }
    }

    /** 历史对话轮次摘要（已脱敏）。 */
    public record HistoryTurn(String question, String answer) {}

    /** 整轮用户输入分段结构，供按优先级执行字符预算裁剪。 */
    public record TurnInputSections(
            String headerSection,
            String contextJson,
            String objectSnapshot,
            List<HistoryTurn> historyTurns,
            String currentPrompt) {}

    /** 整轮输入预算裁剪结果；{@code promptTruncated} 为 true 表示当前用户问题本身无法在预算内完整容纳。 */
    public record TurnInputBudgetResult(String payload, boolean truncated, boolean promptTruncated) {

        public TurnInputBudgetResult(String payload, boolean truncated) {
            this(payload, truncated, false);
        }
    }
}
