package io.github.pinpols.batch.console.domain.audit.service;

import java.util.List;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 流式 SSE 跨分片滑动窗口脱敏缓冲器（AI-SEC-05）：
 * 保留尾部 lookbehind 窗口，每次仅释放确定不跨越敏感标记的安全前缀；
 * 流正常结束时调用 {@link #flush()} 对残余尾部脱敏后一次性释放，流取消时不得调用 {@link #flush()}。
 */
public final class ConsoleAiStreamRedactionBuffer {

    public static final int DEFAULT_LOOKBEHIND_CHARS = 64;

    private final int lookbehindChars;
    private final StringBuilder pending = new StringBuilder();

    public ConsoleAiStreamRedactionBuffer() {
        this(DEFAULT_LOOKBEHIND_CHARS);
    }

    public ConsoleAiStreamRedactionBuffer(int lookbehindChars) {
        this.lookbehindChars = Math.max(0, lookbehindChars);
    }

    /** 追加新的流式分片并返回可安全下发的前缀；若尚不足以确认安全边界则返回空串。 */
    public String append(String delta) {
        if (EmptyValues.isEmpty(delta)) {
            return "";
        }
        pending.append(delta);
        if (pending.length() <= lookbehindChars) {
            return "";
        }
        String snapshot = pending.toString();
        int maxEmitEnd = snapshot.length() - lookbehindChars;
        int safeEmitEnd = computeSafeEmitEnd(snapshot, maxEmitEnd);
        if (safeEmitEnd <= 0) {
            return "";
        }
        String rawPrefix = pending.substring(0, safeEmitEnd);
        pending.delete(0, safeEmitEnd);
        return ConsoleAiSensitiveDataRedactor.redact(rawPrefix);
    }

    /** 流正常结束时调用：对缓冲中残余尾部执行脱敏并一次性释放。 */
    public String flush() {
        if (EmptyValues.isEmpty(pending)) {
            return "";
        }
        String rawTail = pending.toString();
        pending.setLength(0);
        return ConsoleAiSensitiveDataRedactor.redact(rawTail);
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
