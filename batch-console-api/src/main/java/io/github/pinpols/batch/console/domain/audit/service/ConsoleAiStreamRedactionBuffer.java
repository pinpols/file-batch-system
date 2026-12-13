package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;
import java.util.regex.Matcher;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 流式 SSE 跨分片有状态脱敏缓冲器（AI-SEC-05）：
 * 1. 对 PEM 私钥等多行敏感块采用有状态整块抑制：命中 BEGIN 标记后立即输出一次 {@code [REDACTED_SECRET]}
 *    并持续丢弃后续正文直到确认 END 标记，防止不定长私钥正文跨分片泄露；未闭合即结束时直接丢弃残余正文。
 * 2. 对其余单行/有限长度敏感凭据保留尾部 lookbehind 滑动窗口，仅释放确定不跨越敏感标记的安全前缀；
 *    流正常结束时调用 {@link #flush()} 对残余尾部脱敏后一次性释放，流取消或异常中断时调用 {@link #discard()}。
 */
public final class ConsoleAiStreamRedactionBuffer {

    public static final int DEFAULT_LOOKBEHIND_CHARS = 64;

    private final int lookbehindChars;
    private final StringBuilder pending = new StringBuilder();
    private boolean inPrivateKeyBlock;

    public ConsoleAiStreamRedactionBuffer() {
        this(DEFAULT_LOOKBEHIND_CHARS);
    }

    public ConsoleAiStreamRedactionBuffer(int lookbehindChars) {
        this.lookbehindChars = Math.max(0, lookbehindChars);
    }

    /** 追加新的流式分片并返回可安全下发的前缀；若尚不足以确认安全边界或处于敏感块抑制期则返回空串。 */
    public String append(String delta) {
        if (EmptyValues.isEmpty(delta)) {
            return "";
        }
        pending.append(delta);
        StringBuilder emitted = new StringBuilder();
        while (!EmptyValues.isEmpty(pending)) {
            if (inPrivateKeyBlock) {
                if (!consumePrivateKeyBlock()) {
                    break;
                }
                continue;
            }
            if (enterPrivateKeyBlockIfPresent(emitted)) {
                continue;
            }
            if (pending.length() <= lookbehindChars) {
                break;
            }
            String snapshot = pending.toString();
            int maxEmitEnd = snapshot.length() - lookbehindChars;
            int safeEmitEnd = computeSafeEmitEnd(snapshot, maxEmitEnd);
            if (safeEmitEnd <= 0) {
                break;
            }
            String rawPrefix = pending.substring(0, safeEmitEnd);
            pending.delete(0, safeEmitEnd);
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(rawPrefix));
            break;
        }
        return emitted.toString();
    }

    /** 流正常结束时调用：对缓冲中残余尾部执行脱敏并一次性释放；未闭合私钥块直接丢弃以防泄露正文。 */
    public String flush() {
        if (EmptyValues.isEmpty(pending)) {
            return "";
        }
        StringBuilder emitted = new StringBuilder();
        while (!EmptyValues.isEmpty(pending)) {
            if (inPrivateKeyBlock) {
                if (!consumePrivateKeyBlock()) {
                    // 未收到 END 标记即结束：丢弃未闭合私钥正文，避免泄露。
                    pending.setLength(0);
                    break;
                }
                continue;
            }
            if (enterPrivateKeyBlockIfPresent(emitted)) {
                continue;
            }
            String rawTail = pending.toString();
            pending.setLength(0);
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(rawTail));
            break;
        }
        return emitted.toString();
    }

    /** 流取消或异常中断时调用：立即丢弃尚未确认安全的缓冲内容。 */
    public void discard() {
        pending.setLength(0);
        inPrivateKeyBlock = false;
    }

    private boolean enterPrivateKeyBlockIfPresent(StringBuilder emitted) {
        String snapshot = pending.toString();
        Matcher beginMatcher = ConsoleAiSensitiveDataRedactor.PRIVATE_KEY_BEGIN_PATTERN.matcher(snapshot);
        if (!beginMatcher.find()) {
            return false;
        }
        if (beginMatcher.start() > 0) {
            String safePrefix = snapshot.substring(0, beginMatcher.start());
            emitted.append(ConsoleAiSensitiveDataRedactor.redact(safePrefix));
        }
        emitted.append(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
        pending.delete(0, beginMatcher.end());
        inPrivateKeyBlock = true;
        return true;
    }

    private boolean consumePrivateKeyBlock() {
        String snapshot = pending.toString();
        Matcher endMatcher = ConsoleAiSensitiveDataRedactor.PRIVATE_KEY_END_PATTERN.matcher(snapshot);
        if (endMatcher.find()) {
            pending.delete(0, endMatcher.end());
            inPrivateKeyBlock = false;
            return true;
        }
        // 仅保留末尾窗口用于匹配跨分片的 END 标记，防止超长私钥正文导致内存无界增长。
        if (pending.length() > lookbehindChars) {
            pending.delete(0, pending.length() - lookbehindChars);
        }
        return false;
    }

    private int computeSafeEmitEnd(String snapshot, int maxEmitEnd) {
        int safeEnd = maxEmitEnd;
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
}
