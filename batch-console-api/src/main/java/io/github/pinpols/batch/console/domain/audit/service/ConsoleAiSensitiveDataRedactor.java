package io.github.pinpols.batch.console.domain.audit.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Console AI 确定性敏感信息脱敏器（L3/L4）：
 * 对日志摘录、错误正文、动态证据、流式分片、历史会话与分享回显执行统一脱敏，
 * 阻断凭据、密钥、连接串口令与常见个人敏感信息入模或二次泄露，同时保留正常业务编码与时间字段。
 */
public final class ConsoleAiSensitiveDataRedactor {

    public static final String REDACTED_SECRET = "[REDACTED_SECRET]";
    public static final String REDACTED_PII = "[REDACTED_PII]";

    /** PEM 私钥块起止标记（供流式缓冲器执行有状态整块抑制，防止跨分片泄露私钥正文）。 */
    static final Pattern PRIVATE_KEY_BEGIN_PATTERN = Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----");

    static final Pattern PRIVATE_KEY_END_PATTERN = Pattern.compile("-----END [A-Z ]*PRIVATE KEY-----");

    /** PEM 私钥块（含未闭合私钥块，统一视为敏感内容直至当前输入结束，与流式安全语义一致）。 */
    private static final Pattern PRIVATE_KEY_PATTERN = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----(?:[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----|[\\s\\S]*)");

    /** JDBC 连接串中的账号口令段。 */
    private static final Pattern JDBC_CREDENTIAL_PATTERN =
            Pattern.compile("jdbc:[^\\s'\"]+://[^\\s'\":/]+:[^\\s'\"@]+@");

    /** Bearer Token。 */
    static final Pattern BEARER_TOKEN_PATTERN = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}");

    /** JWT 三段式令牌。 */
    static final Pattern JWT_PATTERN = Pattern.compile("\\beyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    /** 常见 API Key / Personal Access Token 前缀。 */
    static final Pattern API_KEY_PREFIX_PATTERN =
            Pattern.compile("\\b(?:sk-[A-Za-z0-9_-]{8,}|ak-[A-Za-z0-9_-]{8,}|ghp_[A-Za-z0-9]{10,})");

    /** 键值对敏感凭据前缀（供流式缓冲器进入有状态值抑制）。 */
    static final Pattern KEY_VALUE_SECRET_PREFIX_PATTERN = Pattern.compile(
            "(?i)\\b([a-z0-9_-]*(?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|signing[_-]?key|credential))"
                    + "(['\"]?\\s*[:=]\\s*)");

    /**
     * 常见键值对口令/密钥/令牌（保留键名、分隔符与引号形态，完整替换带空格的引号值、未闭合引号值或非引号值）。
     *
     * <p>覆盖 {@code access_token}、{@code refresh_token}、{@code client_secret}、{@code db_password} 等组合字段，
     * 通过词尾边界排除 {@code max_tokens}、{@code promptTokens}、{@code tokenCount} 等非凭据计数字段。
     */
    private static final Pattern KEY_VALUE_SECRET_PATTERN = Pattern.compile(
            "(?i)\\b([a-z0-9_-]*(?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|signing[_-]?key|credential))"
                    + "(['\"]?\\s*[:=]\\s*)"
                    + "(?:\"((?:[^\"\\\\\\r\\n]|\\\\.)*)(?:\"|$|(?=\\r|\\n))|'((?:[^'\\\\\\r\\n]|\\\\.)*)(?:'|$|(?=\\r|\\n))|([^\\s,;'\"}&]+))");

    /** 18 位中国大陆居民身份证号。 */
    private static final Pattern CHINA_ID_CARD_PATTERN = Pattern.compile(
            "(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)");

    /** 16-19 位银行卡号。 */
    private static final Pattern BANK_CARD_PATTERN = Pattern.compile("(?<!\\d)[1-9]\\d{15,18}(?!\\d)");

    /** 11 位中国大陆手机号。 */
    private static final Pattern CHINA_MOBILE_PATTERN = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 邮箱地址。 */
    private static final Pattern EMAIL_PATTERN = Pattern.compile("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b");

    private static final List<Pattern> ALL_PATTERNS = List.of(
            PRIVATE_KEY_PATTERN,
            JDBC_CREDENTIAL_PATTERN,
            BEARER_TOKEN_PATTERN,
            JWT_PATTERN,
            API_KEY_PREFIX_PATTERN,
            KEY_VALUE_SECRET_PATTERN,
            CHINA_ID_CARD_PATTERN,
            BANK_CARD_PATTERN,
            CHINA_MOBILE_PATTERN,
            EMAIL_PATTERN);

    private ConsoleAiSensitiveDataRedactor() {}

    /**
     * 对输入文本执行确定性 L4 机密与 L3 PII 脱敏。
     *
     * <p>幂等：对已包含 {@code [REDACTED_SECRET]} / {@code [REDACTED_PII]} 的文本再次脱敏结果不变。
     */
    public static String redact(String input) {
        if (EmptyValues.isEmpty(input)) {
            return input;
        }
        String result = replaceAll(PRIVATE_KEY_PATTERN, input, REDACTED_SECRET);
        result = replaceAll(JDBC_CREDENTIAL_PATTERN, result, REDACTED_SECRET);
        result = replaceAll(BEARER_TOKEN_PATTERN, result, REDACTED_SECRET);
        result = replaceAll(JWT_PATTERN, result, REDACTED_SECRET);
        result = replaceAll(API_KEY_PREFIX_PATTERN, result, REDACTED_SECRET);
        result = redactKeyValueSecrets(result);
        result = replaceAll(CHINA_ID_CARD_PATTERN, result, REDACTED_PII);
        result = replaceAll(BANK_CARD_PATTERN, result, REDACTED_PII);
        result = replaceAll(CHINA_MOBILE_PATTERN, result, REDACTED_PII);
        result = replaceAll(EMAIL_PATTERN, result, REDACTED_PII);
        return result;
    }

    /** 供同包流式滑动窗口缓冲器识别跨边界匹配区间，避免将敏感串拆半提前释放。 */
    static List<MatchRange> findMatchRanges(String text) {
        if (EmptyValues.isEmpty(text)) {
            return List.of();
        }
        List<MatchRange> ranges = new ArrayList<>();
        for (Pattern pattern : ALL_PATTERNS) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                ranges.add(new MatchRange(matcher.start(), matcher.end()));
            }
        }
        ranges.sort(Comparator.comparingInt(MatchRange::start).thenComparingInt(MatchRange::end));
        return ranges;
    }

    private static String replaceAll(Pattern pattern, String input, String replacement) {
        Matcher matcher = pattern.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        return matcher.replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static String redactKeyValueSecrets(String input) {
        Matcher matcher = KEY_VALUE_SECRET_PATTERN.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        StringBuilder out = new StringBuilder(input.length());
        int cursor = 0;
        do {
            out.append(input, cursor, matcher.start());
            out.append(matcher.group(1));
            out.append(matcher.group(2));
            if (matcher.group(3) != null) {
                out.append('"').append(REDACTED_SECRET).append('"');
            } else if (matcher.group(4) != null) {
                out.append('\'').append(REDACTED_SECRET).append('\'');
            } else {
                out.append(REDACTED_SECRET);
            }
            cursor = matcher.end();
        } while (matcher.find());
        out.append(input, cursor, input.length());
        return out.toString();
    }

    record MatchRange(int start, int end) {}
}
