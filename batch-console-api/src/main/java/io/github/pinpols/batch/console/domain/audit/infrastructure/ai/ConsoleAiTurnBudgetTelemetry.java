package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 单轮 AI 输入的字符与 Token 近似估算，以及与 provider 实际 usage 的偏差对照。
 *
 * <p>估算只服务于字符预算校准：CJK 字符按 1 Token、拉丁字符与空白按 0.25 Token、其余字符按 0.5 Token，
 * 按码点向上取整。它不是计费依据，也不覆盖工具定义、图片和 provider 的内部分词差异；这些部分的
 * 成本仍以 provider usage 与实际账单为准。
 *
 * <p>生产聊天把历史与页面上下文组装进 {@code promptPayload}，调用方通常只需传入 system prompt、
 * 组装后的 payload 和空历史；分项估算保留给需要单独核对历史或模板阈值的场景。
 */
public final class ConsoleAiTurnBudgetTelemetry {

    private static final double CJK_TOKENS_PER_CHARACTER = 1.0d;
    private static final double LATIN_TOKENS_PER_CHARACTER = 0.25d;
    private static final double OTHER_TOKENS_PER_CHARACTER = 0.5d;

    public Estimate estimate(String systemPrompt, String userPrompt, Iterable<String> historyMessages) {
        int systemChars = length(systemPrompt);
        int userChars = length(userPrompt);
        int historyChars = 0;
        if (historyMessages != null) {
            for (String message : historyMessages) {
                historyChars += length(message);
            }
        }
        int totalChars = systemChars + userChars + historyChars;
        return new Estimate(
                systemChars,
                userChars,
                historyChars,
                totalChars,
                estimateTokens(systemPrompt),
                estimateTokens(userPrompt),
                estimateTokens(historyMessages));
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
        return new Calibration(actualPromptTokens, actualCompletionTokens, deviation, ratio);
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

    public record Estimate(
            int systemChars,
            int userChars,
            int historyChars,
            int totalChars,
            int systemTokens,
            int userTokens,
            int historyTokens) {

        public Estimate {
            if (systemChars < 0
                    || userChars < 0
                    || historyChars < 0
                    || systemTokens < 0
                    || userTokens < 0
                    || historyTokens < 0) {
                throw new IllegalArgumentException("budget estimate must not be negative");
            }
        }

        public int estimatedPromptTokens() {
            return systemTokens + userTokens + historyTokens;
        }
    }

    public record Calibration(
            Integer actualPromptTokens,
            Integer actualCompletionTokens,
            double promptTokenDeviation,
            double promptTokenRatio) {

        public boolean measured() {
            return actualPromptTokens != null;
        }

        /** 缺失或非法的 provider usage；调用方不得把它记录成零成本。 */
        public static Calibration unmeasured() {
            return new Calibration(null, null, Double.NaN, Double.NaN);
        }
    }
}
