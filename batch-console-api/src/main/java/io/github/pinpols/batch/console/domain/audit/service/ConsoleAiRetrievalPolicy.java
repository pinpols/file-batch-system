package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;

/**
 * Console AI 检索路由与字符预算裁剪门面（保持既有静态入口兼容）：
 * 具体职责已拆分为 {@link ConsoleAiRetrievalRouter} 与 {@link ConsoleAiBudgetTrimmer}。
 */
public final class ConsoleAiRetrievalPolicy {

    public static final String SKIP_BLANK_PROMPT = "BLANK_PROMPT";
    public static final String SKIP_SHORT_SMALL_TALK = "SHORT_SMALL_TALK";
    public static final String SKIP_LIVE_OBJECT_STATUS_ONLY = "LIVE_OBJECT_STATUS_ONLY";
    public static final String SKIP_LIVE_LIST_QUERY_ONLY = "LIVE_LIST_QUERY_ONLY";

    public static final String TOOL_OUTPUT_TRUNCATED_MARKER = "[已按单次工具输出预算裁剪]";
    public static final String TURN_INPUT_TRUNCATED_MARKER = "[已按整轮输入预算裁剪]";

    private ConsoleAiRetrievalPolicy() {}

    /** 按提问内容与是否已绑定对象级实态快照决定是否执行知识/向量检索。 */
    public static RetrievalDecision decide(String prompt, boolean hasResolvedObjectSnapshot) {
        return ConsoleAiRetrievalRouter.decide(prompt, hasResolvedObjectSnapshot);
    }

    /** 按优先级确定性裁剪整轮用户输入，使其不超过 {@code maxTurnInputChars}。 */
    public static TurnInputBudgetResult enforceTurnInputBudget(TurnInputSections sections, int maxTurnInputChars) {
        return ConsoleAiBudgetTrimmer.enforceTurnInputBudget(sections, maxTurnInputChars);
    }

    /** 为单次工具调用返回文本施加字符上限，超限时确定性截断并追加裁剪标记。 */
    public static String boundToolSummary(String rawOutput, int maxToolOutputChars) {
        return ConsoleAiBudgetTrimmer.boundToolSummary(rawOutput, maxToolOutputChars);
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
