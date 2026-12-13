package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 流式 SSE 跨分片有状态脱敏缓冲器（AI-SEC-05）：
 *
 * <ol>
 *   <li>对 PEM 私钥等多行敏感块采用有状态整块抑制：命中 BEGIN 标记后立即输出一次 {@code [REDACTED_SECRET]}
 *       并持续丢弃后续正文直到确认 END 标记，未闭合即结束时直接丢弃残余正文。
 *   <li>对带引号长凭据、非引号长键值对凭据及超长连续 Token（Bearer/JWT/API Key）采用有状态解析：
 *       识别敏感字段起始位置后立即进入抑制态，直到确认字段结束字符才恢复正常输出，彻底消除固定窗口对不定长凭据的提前泄露。
 *   <li>对其余单行/有限长度敏感内容保留尾部 lookbehind 滑动窗口，仅释放确定不跨越敏感标记的安全前缀；
 *       流正常结束时调用 {@link #flush()} 对残余尾部脱敏后释放，流取消或异常中断时调用 {@link #discard()}。
 * </ol>
 */
public final class ConsoleAiStreamRedactionBuffer {

    public static final int DEFAULT_LOOKBEHIND_CHARS = 64;
    private static final int MAX_PENDING_PREFIX_HOLD = 4096;

    /** 潜在跨分片未闭合的 JWT 或 JDBC 凭据前缀，避免在第二段/口令段到来前提前释放。 */
    private static final Pattern POTENTIAL_LONG_PREFIX_PATTERN =
            Pattern.compile("(?:\\beyJ[A-Za-z0-9_.-]*|jdbc:[^\\s'\"]+://[^\\s'\"@]*)$");

    private enum State {
        NORMAL,
        PRIVATE_KEY_BLOCK,
        QUOTED_SECRET,
        UNQUOTED_SECRET,
        BEARER_TOKEN,
        JWT_TOKEN,
        API_KEY_TOKEN
    }

    private enum TriggerKind {
        PRIVATE_KEY,
        KEY_VALUE,
        BEARER,
        JWT,
        API_KEY
    }

    private record TriggerMatch(TriggerKind kind, int start, int end, String keyPart, String sepPart) {}

    private final int lookbehindChars;
    private final StringBuilder pending = new StringBuilder();
    private State state = State.NORMAL;
    private char activeQuote;
    private boolean quoteEscaped;

    public ConsoleAiStreamRedactionBuffer() {
        this(DEFAULT_LOOKBEHIND_CHARS);
    }

    public ConsoleAiStreamRedactionBuffer(int lookbehindChars) {
        this.lookbehindChars = Math.max(0, lookbehindChars);
    }

    /** 追加新的流式分片并返回可安全下发的前缀；若尚不足以确认安全边界或处于敏感抑制期则返回空串。 */
    public String append(String delta) {
        if (EmptyValues.isEmpty(delta)) {
            return "";
        }
        pending.append(delta);
        return drain(false);
    }

    /** 流正常结束时调用：对缓冲中残余尾部执行脱敏并一次性释放；未闭合敏感块与未闭合凭据正文直接安全丢弃。 */
    public String flush() {
        if (EmptyValues.isEmpty(pending) && state == State.NORMAL) {
            return "";
        }
        String result = drain(true);
        pending.setLength(0);
        resetState();
        return result;
    }

    /** 流取消或异常中断时调用：立即丢弃尚未确认安全的缓冲内容。 */
    public void discard() {
        pending.setLength(0);
        resetState();
    }

    private void resetState() {
        state = State.NORMAL;
        activeQuote = '\0';
        quoteEscaped = false;
    }

    private String drain(boolean endOfStream) {
        StringBuilder emitted = new StringBuilder();
        while (!EmptyValues.isEmpty(pending)) {
            if (state != State.NORMAL) {
                if (!consumeActiveSuppression(endOfStream)) {
                    break;
                }
                continue;
            }
            TriggerMatch earliest = findEarliestTrigger(pending.toString());
            if (earliest != null) {
                int outcome = enterTriggeredState(earliest, emitted, endOfStream);
                if (outcome > 0) {
                    continue;
                }
                if (outcome == 0) {
                    break;
                }
            }
            if (endOfStream) {
                String rawTail = pending.toString();
                pending.setLength(0);
                emitted.append(ConsoleAiSensitiveDataRedactor.redact(rawTail));
                break;
            }
            if (pending.length() <= lookbehindChars) {
                break;
            }
            String snapshot = pending.toString();
            int maxEmitEnd = snapshot.length() - lookbehindChars;
            int safeEmitEnd = computeSafeEmitEnd(snapshot, maxEmitEnd);
            if (safeEmitEnd <= 0) {
                if (pending.length() > MAX_PENDING_PREFIX_HOLD) {
                    // 超长未闭合潜在敏感前缀安全截断丢弃，防止内存无界增长同时杜绝原文泄露。
                    emitted.append(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
                    pending.setLength(0);
                }
                break;
            }
            String rawPrefix = pending.substring(0, safeEmitEnd);
            pending.delete(0, safeEmitEnd);
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(rawPrefix));
            break;
        }
        return emitted.toString();
    }

    private boolean consumeActiveSuppression(boolean endOfStream) {
        return switch (state) {
            case PRIVATE_KEY_BLOCK -> consumePrivateKeyBlock(endOfStream);
            case QUOTED_SECRET -> consumeQuotedSecret(endOfStream);
            case UNQUOTED_SECRET ->
                consumeUntilDelimiter(endOfStream, ConsoleAiStreamRedactionBuffer::isUnquotedSecretChar);
            case BEARER_TOKEN -> consumeUntilDelimiter(endOfStream, ConsoleAiStreamRedactionBuffer::isBearerTokenChar);
            case JWT_TOKEN -> consumeUntilDelimiter(endOfStream, ConsoleAiStreamRedactionBuffer::isJwtChar);
            case API_KEY_TOKEN -> consumeUntilDelimiter(endOfStream, ConsoleAiStreamRedactionBuffer::isApiKeyChar);
            case NORMAL -> true;
        };
    }

    private TriggerMatch findEarliestTrigger(String snapshot) {
        TriggerMatch earliest = null;
        Matcher pem = ConsoleAiSensitiveDataRedactor.PRIVATE_KEY_BEGIN_PATTERN.matcher(snapshot);
        if (pem.find()) {
            earliest = new TriggerMatch(TriggerKind.PRIVATE_KEY, pem.start(), pem.end(), null, null);
        }
        Matcher kv = ConsoleAiSensitiveDataRedactor.KEY_VALUE_SECRET_PREFIX_PATTERN.matcher(snapshot);
        if (kv.find() && (earliest == null || kv.start() < earliest.start())) {
            earliest = new TriggerMatch(TriggerKind.KEY_VALUE, kv.start(), kv.end(), kv.group(1), kv.group(2));
        }
        Matcher bearer = ConsoleAiSensitiveDataRedactor.BEARER_TOKEN_PATTERN.matcher(snapshot);
        if (bearer.find() && (earliest == null || bearer.start() < earliest.start())) {
            earliest = new TriggerMatch(TriggerKind.BEARER, bearer.start(), bearer.end(), null, null);
        }
        Matcher jwt = ConsoleAiSensitiveDataRedactor.JWT_PATTERN.matcher(snapshot);
        if (jwt.find() && (earliest == null || jwt.start() < earliest.start())) {
            earliest = new TriggerMatch(TriggerKind.JWT, jwt.start(), jwt.end(), null, null);
        }
        Matcher apiKey = ConsoleAiSensitiveDataRedactor.API_KEY_PREFIX_PATTERN.matcher(snapshot);
        if (apiKey.find() && (earliest == null || apiKey.start() < earliest.start())) {
            earliest = new TriggerMatch(TriggerKind.API_KEY, apiKey.start(), apiKey.end(), null, null);
        }
        return earliest;
    }

    /**
     * 处理触发点进入有状态抑制。
     *
     * @return {@code 1} 表示已消费并进入/完成状态转换，需继续循环；{@code 0} 表示需等待后续分片；{@code -1} 表示非有效触发，走常规窗口逻辑。
     */
    private int enterTriggeredState(TriggerMatch match, StringBuilder emitted, boolean endOfStream) {
        if (match.kind() == TriggerKind.KEY_VALUE) {
            return enterKeyValueState(match, emitted, endOfStream);
        }
        if (match.start() > 0) {
            String safePrefix = pending.substring(0, match.start());
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(safePrefix));
        }
        emitted.append(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
        pending.delete(0, match.end());
        state = switch (match.kind()) {
            case PRIVATE_KEY -> State.PRIVATE_KEY_BLOCK;
            case BEARER -> State.BEARER_TOKEN;
            case JWT -> State.JWT_TOKEN;
            case API_KEY -> State.API_KEY_TOKEN;
            case KEY_VALUE -> State.NORMAL;
        };
        return 1;
    }

    private int enterKeyValueState(TriggerMatch match, StringBuilder emitted, boolean endOfStream) {
        if (match.end() >= pending.length()) {
            if (endOfStream) {
                return -1;
            }
            // key= 恰在当前缓冲末尾：先安全释放 key 之前的前缀，保留 key= 等待下一字符确认值形态。
            if (match.start() > 0) {
                String safePrefix = pending.substring(0, match.start());
                pending.delete(0, match.start());
                emitted.append(ConsoleAiSensitiveDataRedactor.redact(safePrefix));
            }
            return 0;
        }
        char firstValueChar = pending.charAt(match.end());
        if (match.start() > 0) {
            String safePrefix = pending.substring(0, match.start());
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(safePrefix));
        }
        emitted.append(match.keyPart()).append(match.sepPart());
        if (firstValueChar == '"' || firstValueChar == '\'') {
            emitted.append(firstValueChar)
                    .append(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                    .append(firstValueChar);
            pending.delete(0, match.end() + 1);
            activeQuote = firstValueChar;
            quoteEscaped = false;
            state = State.QUOTED_SECRET;
            return 1;
        }
        if (isUnquotedSecretChar(firstValueChar)) {
            emitted.append(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
            pending.delete(0, match.end() + 1);
            state = State.UNQUOTED_SECRET;
            return 1;
        }
        // key= 紧跟空白或分隔符，无敏感值：仅释放 key 与分隔符本身，保留后续字符继续解析。
        pending.delete(0, match.end());
        return 1;
    }

    private boolean consumePrivateKeyBlock(boolean endOfStream) {
        String snapshot = pending.toString();
        Matcher endMatcher = ConsoleAiSensitiveDataRedactor.PRIVATE_KEY_END_PATTERN.matcher(snapshot);
        if (endMatcher.find()) {
            pending.delete(0, endMatcher.end());
            state = State.NORMAL;
            return true;
        }
        if (endOfStream) {
            pending.setLength(0);
            state = State.NORMAL;
            return false;
        }
        if (pending.length() > lookbehindChars) {
            pending.delete(0, pending.length() - lookbehindChars);
        }
        return false;
    }

    private boolean consumeQuotedSecret(boolean endOfStream) {
        for (int i = 0; i < pending.length(); i++) {
            char ch = pending.charAt(i);
            if (quoteEscaped) {
                quoteEscaped = false;
                continue;
            }
            if (ch == '\\') {
                quoteEscaped = true;
                continue;
            }
            if (ch == activeQuote) {
                pending.delete(0, i + 1);
                resetState();
                return true;
            }
            if (ch == '\r' || ch == '\n') {
                // 未闭合引号遇到换行即视为结束，保留换行符本身。
                pending.delete(0, i);
                resetState();
                return true;
            }
        }
        pending.setLength(0);
        if (endOfStream) {
            resetState();
        }
        return false;
    }

    private boolean consumeUntilDelimiter(boolean endOfStream, CharPredicate isSecretChar) {
        for (int i = 0; i < pending.length(); i++) {
            if (!isSecretChar.test(pending.charAt(i))) {
                pending.delete(0, i);
                state = State.NORMAL;
                return true;
            }
        }
        pending.setLength(0);
        if (endOfStream) {
            state = State.NORMAL;
        }
        return false;
    }

    private int computeSafeEmitEnd(String snapshot, int maxEmitEnd) {
        int safeEnd = maxEmitEnd;
        Matcher potentialPrefix = POTENTIAL_LONG_PREFIX_PATTERN.matcher(snapshot);
        if (potentialPrefix.find() && potentialPrefix.start() < safeEnd) {
            safeEnd = potentialPrefix.start();
        }
        List<ConsoleAiSensitiveDataRedactor.MatchRange> ranges =
                ConsoleAiSensitiveDataRedactor.findMatchRanges(snapshot);
        for (ConsoleAiSensitiveDataRedactor.MatchRange range : ranges) {
            if (range.start() >= safeEnd) {
                continue;
            }
            if (range.end() <= safeEnd) {
                continue;
            }
            if (range.start() > 0) {
                safeEnd = range.start();
                continue;
            }
            if (range.end() < snapshot.length()) {
                safeEnd = range.end();
                break;
            }
            return 0;
        }
        return safeEnd;
    }

    private static boolean isUnquotedSecretChar(char ch) {
        return !Character.isWhitespace(ch)
                && ch != ','
                && ch != ';'
                && ch != '\''
                && ch != '"'
                && ch != '}'
                && ch != '&';
    }

    private static boolean isBearerTokenChar(char ch) {
        return isAsciiAlphaNum(ch)
                || ch == '.'
                || ch == '_'
                || ch == '~'
                || ch == '+'
                || ch == '/'
                || ch == '='
                || ch == '-';
    }

    private static boolean isJwtChar(char ch) {
        return isAsciiAlphaNum(ch) || ch == '_' || ch == '-';
    }

    private static boolean isApiKeyChar(char ch) {
        return isAsciiAlphaNum(ch) || ch == '_' || ch == '-';
    }

    private static boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }

    @FunctionalInterface
    private interface CharPredicate {
        boolean test(char ch);
    }
}
