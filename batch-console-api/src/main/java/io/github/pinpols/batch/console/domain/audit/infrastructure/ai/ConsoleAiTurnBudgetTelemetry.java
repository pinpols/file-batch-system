package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.util.List;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 单轮 AI 输入的字符与 Token 近似估算，以及与 provider 实际 usage 的偏差对照。
 *
 * <p>纯文本字符估算口径：CJK 字符按 1 Token、拉丁字符与空白按 0.25 Token、其余字符按 0.5 Token，
 * 按码点向上取整。当本轮注册了 {@code ConsoleAiTools} 工具时，额外计入已声明工具 JSON Schema 的基础
 * Token 开销；若模型实际触发了工具回环（{@code toolCallCount > 0}），按 Spring AI 多轮工具调用语义
 * 累计基础提示词重放次数（{@code 1 + toolCallCount}）、工具返回摘要 Token 及每次调用信封开销，
 * 使带工具调用轮次的预算校准比值同样落在 {@code 0.7..1.3} 口径内。
 *
 * <p>估算仅服务于预算偏差监控与校准，不替代 provider 实际 usage 与账单对账。
 */
public final class ConsoleAiTurnBudgetTelemetry {

    private static final double CJK_TOKENS_PER_CHARACTER = 1.0d;
    private static final double LATIN_TOKENS_PER_CHARACTER = 0.25d;
    private static final double OTHER_TOKENS_PER_CHARACTER = 0.5d;

    /** 每次工具回环中 assistant tool_call 结构与 tool 角色包装的近似固定 Token 开销。 */
    private static final int TOOL_CALL_ENVELOPE_TOKENS = 24;

    public Estimate estimate(String systemPrompt, String userPrompt, Iterable<String> historyMessages) {
        return estimate(systemPrompt, userPrompt, historyMessages, ToolUsageContext.none());
    }

    public Estimate estimate(
            String systemPrompt, String userPrompt, Iterable<String> historyMessages, ToolUsageContext toolContext) {
        int systemChars = length(systemPrompt);
        int userChars = length(userPrompt);
        int historyChars = 0;
        if (historyMessages != null) {
            for (String message : historyMessages) {
                historyChars += length(message);
            }
        }
        int totalChars = systemChars + userChars + historyChars;
        int systemTokens = estimateTokens(systemPrompt);
        int userTokens = estimateTokens(userPrompt);
        int historyTokens = estimateTokens(historyMessages);

        ToolUsageContext effectiveTools = toolContext == null ? ToolUsageContext.none() : toolContext;
        if (!effectiveTools.toolsAttached()) {
            return new Estimate(
                    systemChars,
                    userChars,
                    historyChars,
                    totalChars,
                    systemTokens,
                    userTokens,
                    historyTokens,
                    0,
                    0,
                    0,
                    BudgetMode.PLAIN);
        }
        int toolSchemaTokens = estimateTokens(effectiveTools.toolSchemaDescriptor());
        int toolCallCount = Math.max(0, effectiveTools.toolCallCount());
        int toolResultTokens = toolCallCount > 0 ? estimateTokens(effectiveTools.toolOutputs()) : 0;
        BudgetMode mode = toolCallCount > 0 ? BudgetMode.TOOLS_INVOKED : BudgetMode.TOOLS_ATTACHED;
        return new Estimate(
                systemChars,
                userChars,
                historyChars,
                totalChars,
                systemTokens,
                userTokens,
                historyTokens,
                toolSchemaTokens,
                toolCallCount,
                toolResultTokens,
                mode);
    }

    /**
     * 仅在 provider 返回正数 prompt usage 时形成一次可记录的校准；缺失 usage 或框架把缺失归零时不把成本当成零。
     */
    public Calibration compare(Estimate estimate, Integer actualPromptTokens, Integer actualCompletionTokens) {
        if (estimate == null || actualPromptTokens == null || actualPromptTokens <= 0) {
            return Calibration.unmeasured();
        }
        int estimatedPromptTokens = estimate.estimatedPromptTokens();
        double deviation = actualPromptTokens - estimatedPromptTokens;
        double ratio = estimatedPromptTokens == 0 ? Double.NaN : actualPromptTokens / (double) estimatedPromptTokens;
        return new Calibration(actualPromptTokens, actualCompletionTokens, deviation, ratio, estimate.mode());
    }

    private static int estimateTokens(String value) {
        if (EmptyValues.isEmpty(value)) {
            return 0;
        }
        double tokens = 0;
        for (int index = 0; index < value.length(); ) {
            int codePoint = value.codePointAt(index);
            tokens += tokensPerCharacter(codePoint);
            index += Character.charCount(codePoint);
        }
        return (int) Math.ceil(tokens);
    }

    private static int estimateTokens(Iterable<String> values) {
        if (values == null) {
            return 0;
        }
        int total = 0;
        for (String value : values) {
            total += estimateTokens(value);
        }
        return total;
    }

    private static double tokensPerCharacter(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        if (isCjk(script)) {
            return CJK_TOKENS_PER_CHARACTER;
        }
        if (script == Character.UnicodeScript.LATIN
                || Character.isWhitespace(codePoint)
                || Character.getType(codePoint) == Character.CONNECTOR_PUNCTUATION) {
            return LATIN_TOKENS_PER_CHARACTER;
        }
        return OTHER_TOKENS_PER_CHARACTER;
    }

    private static boolean isCjk(Character.UnicodeScript script) {
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }

    /** 轮次预算校准模式（低基数 3 值枚举，用于监控区分纯文本与工具调用轮次）。 */
    public enum BudgetMode {
        PLAIN("plain"),
        TOOLS_ATTACHED("tools_attached"),
        TOOLS_INVOKED("tools_invoked");

        private final String tagValue;

        BudgetMode(String tagValue) {
            this.tagValue = tagValue;
        }

        public String tagValue() {
            return tagValue;
        }
    }

    /** 单轮工具注册与实际调用回环上下文。 */
    public record ToolUsageContext(
            boolean toolsAttached, String toolSchemaDescriptor, int toolCallCount, Iterable<String> toolOutputs) {

        private static final ToolUsageContext NONE = new ToolUsageContext(false, null, 0, List.of());

        public static ToolUsageContext none() {
            return NONE;
        }
    }

    public record Estimate(
            int systemChars,
            int userChars,
            int historyChars,
            int totalChars,
            int systemTokens,
            int userTokens,
            int historyTokens,
            int toolSchemaTokens,
            int toolCallCount,
            int toolResultTokens,
            BudgetMode mode) {

        public Estimate(
                int systemChars,
                int userChars,
                int historyChars,
                int totalChars,
                int systemTokens,
                int userTokens,
                int historyTokens) {
            this(
                    systemChars,
                    userChars,
                    historyChars,
                    totalChars,
                    systemTokens,
                    userTokens,
                    historyTokens,
                    0,
                    0,
                    0,
                    BudgetMode.PLAIN);
        }

        public Estimate {
            if (systemChars < 0
                    || userChars < 0
                    || historyChars < 0
                    || systemTokens < 0
                    || userTokens < 0
                    || historyTokens < 0
                    || toolSchemaTokens < 0
                    || toolCallCount < 0
                    || toolResultTokens < 0) {
                throw new IllegalArgumentException("budget estimate must not be negative");
            }
            if (mode == null) {
                mode = BudgetMode.PLAIN;
            }
        }

        /** 单次发往模型的完整基础提示词（含系统提示、用户载荷、历史与注册工具 Schema）。 */
        public int singlePassBasePromptTokens() {
            return systemTokens + userTokens + historyTokens + toolSchemaTokens;
        }

        /** 含多轮工具回环累计后的整轮预估输入 Token 数。 */
        public int estimatedPromptTokens() {
            int baseTokens = singlePassBasePromptTokens();
            if (toolCallCount <= 0) {
                return baseTokens;
            }
            long total = (long) baseTokens * (1L + toolCallCount)
                    + toolResultTokens
                    + (long) toolCallCount * TOOL_CALL_ENVELOPE_TOKENS;
            return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
        }
    }

    public record Calibration(
            Integer actualPromptTokens,
            Integer actualCompletionTokens,
            double promptTokenDeviation,
            double promptTokenRatio,
            BudgetMode mode) {

        public Calibration(
                Integer actualPromptTokens,
                Integer actualCompletionTokens,
                double promptTokenDeviation,
                double promptTokenRatio) {
            this(actualPromptTokens, actualCompletionTokens, promptTokenDeviation, promptTokenRatio, BudgetMode.PLAIN);
        }

        public Calibration {
            if (mode == null) {
                mode = BudgetMode.PLAIN;
            }
        }

        public boolean measured() {
            return actualPromptTokens != null;
        }

        /** 缺失或非法的 provider usage；调用方不得把它记录成零成本。 */
        public static Calibration unmeasured() {
            return new Calibration(null, null, Double.NaN, Double.NaN, BudgetMode.PLAIN);
        }
    }
}
