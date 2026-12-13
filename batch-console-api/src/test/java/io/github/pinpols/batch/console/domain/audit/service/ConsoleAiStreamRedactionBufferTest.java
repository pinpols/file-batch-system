package io.github.pinpols.batch.console.domain.audit.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 流式 SSE 跨分片脱敏缓冲器:滑动窗口、边界安全与普通文本透传")
class ConsoleAiStreamRedactionBufferTest {

    @Test
    @DisplayName("敏感凭据按 3-5 字符跨多帧拆分时，任何单帧均不提前泄露明文，flush 后完整脱敏输出")
    void shouldNeverLeakPlaintextAcrossSmallChunksForSecrets() {
        String prefix = "A".repeat(70) + " ";
        String syntheticApiKey = String.join("-", "sk", "live1234567890");
        String secretPayload = "auth=Bearer secret_token_123456 password=TopSecret!99 key=" + syntheticApiKey;
        String suffix = " " + "B".repeat(70);
        String full = prefix + secretPayload + suffix;

        ConsoleAiStreamRedactionBuffer buffer = new ConsoleAiStreamRedactionBuffer();
        List<String> frames = new ArrayList<>();
        int index = 0;
        while (index < full.length()) {
            int step = (index % 3) + 3;
            int end = Math.min(full.length(), index + step);
            String emitted = buffer.append(full.substring(index, end));
            if (!emitted.isEmpty()) {
                frames.add(emitted);
                assertThat(emitted)
                        .doesNotContain("secret_token")
                        .doesNotContain("TopSecret")
                        .doesNotContain("sk-live");
            }
            index = end;
        }
        String tail = buffer.flush();
        if (!tail.isEmpty()) {
            frames.add(tail);
        }

        String combined = String.join("", frames);
        assertThat(combined)
                .doesNotContain("secret_token_123456")
                .doesNotContain("TopSecret!99")
                .doesNotContain("sk-live1234567890")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .startsWith(prefix)
                .endsWith(suffix);
    }

    @Test
    @DisplayName("敏感串跨 2 帧与 3 帧拆分且总长小于窗口时，任何帧不泄露明文且完整脱敏")
    void shouldBufferShortSplitSecretUntilFlush() {
        ConsoleAiStreamRedactionBuffer twoFrame = new ConsoleAiStreamRedactionBuffer();
        String firstTwo = twoFrame.append("Bearer sec");
        String secondTwo = twoFrame.append("ret_token_123456");
        String flushTwo = twoFrame.flush();
        assertThat(firstTwo).isEmpty();
        assertThat(secondTwo).doesNotContain("secret_token").doesNotContain("ret_token");
        assertThat(firstTwo + secondTwo + flushTwo).isEqualTo(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);

        ConsoleAiStreamRedactionBuffer threeFrame = new ConsoleAiStreamRedactionBuffer();
        String f1 = threeFrame.append("pass");
        String f2 = threeFrame.append("word=Top");
        String f3 = threeFrame.append("Secret!99");
        String f4 = threeFrame.flush();
        assertThat(f1).isEmpty();
        assertThat(f2).doesNotContain("Top");
        assertThat(f3).doesNotContain("Secret");
        assertThat(f1 + f2 + f3 + f4).isEqualTo("password=" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
    }

    @Test
    @DisplayName("普通业务文本流式透传:拼接所有释放帧与 flush 后与原文完全一致")
    void shouldPassThroughNormalBusinessTextIntact() {
        String text = "作业 JOB_SETTLE 在 2026-12-13T08:00:00Z 失败，instanceId=12345，租户 tenant-alpha，"
                + "请前往控制台核查下游超时原因与重跑窗口，确认依赖状态后再触发恢复流程。";
        ConsoleAiStreamRedactionBuffer buffer = new ConsoleAiStreamRedactionBuffer();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i += 10) {
            String chunk = text.substring(i, Math.min(text.length(), i + 10));
            out.append(buffer.append(chunk));
        }
        out.append(buffer.flush());

        assertThat(out.toString()).isEqualTo(text);
        assertThat(buffer.flush()).isEmpty();
    }

    @Test
    @DisplayName("多行超长 PEM 私钥按任意分片切分时全程抑制正文，且保留前后安全文本")
    void shouldSuppressMultiLinePrivateKeyAcrossArbitraryChunksWithoutLeakingBody() {
        String prefix = "排查日志如下：";
        String pemBegin = String.join(" ", "-----BEGIN", "PRIVATE KEY-----");
        String pemEnd = String.join(" ", "-----END", "PRIVATE KEY-----");
        String bodyLine1 = "synthetic-private-body-line-one-0001";
        String bodyLine2 = "synthetic-private-body-line-two-0002";
        String pemBlock = pemBegin + "\n" + (bodyLine1 + "\n").repeat(30) + bodyLine2 + "\n" + pemEnd;
        String suffix = "\n请尽快轮换该凭据。";
        String full = prefix + pemBlock + suffix;

        ConsoleAiStreamRedactionBuffer buffer = new ConsoleAiStreamRedactionBuffer();
        StringBuilder combined = new StringBuilder();
        int cursor = 0;
        while (cursor < full.length()) {
            int step = (cursor % 7) + 4;
            int end = Math.min(full.length(), cursor + step);
            String emitted = buffer.append(full.substring(cursor, end));
            assertThat(emitted).doesNotContain(bodyLine1).doesNotContain(bodyLine2);
            combined.append(emitted);
            cursor = end;
        }
        String tail = buffer.flush();
        assertThat(tail).doesNotContain(bodyLine1).doesNotContain(bodyLine2);
        combined.append(tail);

        assertThat(combined.toString())
                .startsWith(prefix)
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .endsWith(suffix)
                .doesNotContain(bodyLine1)
                .doesNotContain(bodyLine2)
                .doesNotContain("BEGIN PRIVATE KEY")
                .doesNotContain("END PRIVATE KEY");
    }

    @Test
    @DisplayName("未闭合 PEM 私钥块在异常结束或 flush/discard 时丢弃正文不泄露")
    void shouldDropUnclosedPrivateKeyBodyOnFlushAndDiscard() {
        String rsaBegin = String.join(" ", "-----BEGIN", "RSA PRIVATE KEY-----");
        String pkcs8Begin = String.join(" ", "-----BEGIN", "PRIVATE KEY-----");
        ConsoleAiStreamRedactionBuffer flushBuffer = new ConsoleAiStreamRedactionBuffer();
        String first = flushBuffer.append("前缀 " + rsaBegin + "\n");
        String second = flushBuffer.append("unclosed-synthetic-body-line-0001\n".repeat(10));
        String flushed = flushBuffer.flush();

        assertThat(first + second + flushed)
                .contains("前缀 ")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .doesNotContain("unclosed-synthetic-body-line-0001");

        ConsoleAiStreamRedactionBuffer cancelBuffer = new ConsoleAiStreamRedactionBuffer();
        cancelBuffer.append(pkcs8Begin + "\ncancelled-synthetic-body-0002");
        cancelBuffer.discard();
        assertThat(cancelBuffer.flush()).isEmpty();
    }

    @Test
    @DisplayName("超长带引号密码与连续 Token 逐字符及任意切分位置遍历时绝不提前泄露明文")
    void shouldNeverLeakLongQuotedPasswordOrContinuousTokensAcrossAllSplitPositions() {
        String longSecret = "SYNTHETIC_SECRET_VALUE_".repeat(8); // 184 chars > 64 window
        String longQuoted = "prefix password=\"" + longSecret + "\" suffix";
        String longEscapedQuoted = "prefix client_secret=\"SYNTHETIC_ESC_\\\"_" + "X".repeat(140) + "\" tail";
        String longUnquoted = "prefix access_token=SYNTHETIC_UNQUOTED_" + "Y".repeat(160) + " tail";
        String longBearer = "Authorization: Bearer SYNTHETIC_BEARER_" + "Z".repeat(160) + " end";
        String longJwt =
                "jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ" + "A".repeat(120) + "In0.SIG_" + "B".repeat(120) + " end";

        for (String payload : List.of(longQuoted, longEscapedQuoted, longUnquoted, longBearer, longJwt)) {
            String bulkRedacted = ConsoleAiSensitiveDataRedactor.redact(payload);
            // 逐字符模拟最恶劣的 SSE 分片
            String charByChar = streamWithChunkSize(payload, 1, "SYNTHETIC_");
            assertThat(charByChar)
                    .doesNotContain("SYNTHETIC_")
                    .doesNotContain("AAAAAAAA")
                    .doesNotContain("BBBBBBBB")
                    .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
            assertThat(charByChar).isEqualTo(bulkRedacted);
        }

        // 遍历任意两段切分位置，验证不会在任何切分边界发生泄露
        for (int split = 1; split < longQuoted.length(); split++) {
            ConsoleAiStreamRedactionBuffer buffer = new ConsoleAiStreamRedactionBuffer();
            String p1 = buffer.append(longQuoted.substring(0, split));
            String p2 = buffer.append(longQuoted.substring(split));
            String tail = buffer.flush();
            assertThat(p1).doesNotContain("SYNTHETIC_");
            assertThat(p2).doesNotContain("SYNTHETIC_");
            assertThat(tail).doesNotContain("SYNTHETIC_");
            assertThat(p1 + p2 + tail).isEqualTo(ConsoleAiSensitiveDataRedactor.redact(longQuoted));
        }
    }

    @Test
    @DisplayName("未闭合超长带引号凭据流式输出与普通脱敏语义一致，不泄露正文且不影响后续换行安全内容")
    void shouldSuppressUnclosedLongQuotedCredentialConsistentlyWithBulkRedaction() {
        String payload = "err password=\"SYNTHETIC_UNCLOSED_" + "Q".repeat(150) + "\nnext_safe_line=ok";
        String streamed = streamWithChunkSize(payload, 5, "SYNTHETIC_UNCLOSED");
        String bulk = ConsoleAiSensitiveDataRedactor.redact(payload);

        assertThat(streamed)
                .doesNotContain("SYNTHETIC_UNCLOSED")
                .doesNotContain("QQQQQQ")
                .contains("password=\"" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET + "\"")
                .endsWith("\nnext_safe_line=ok")
                .isEqualTo(bulk);
    }

    private static String streamWithChunkSize(String input, int chunkSize, String forbiddenToken) {
        ConsoleAiStreamRedactionBuffer buffer = new ConsoleAiStreamRedactionBuffer();
        StringBuilder combined = new StringBuilder();
        for (int i = 0; i < input.length(); i += chunkSize) {
            String chunk = input.substring(i, Math.min(input.length(), i + chunkSize));
            String emitted = buffer.append(chunk);
            assertThat(emitted).doesNotContain(forbiddenToken);
            combined.append(emitted);
        }
        String tail = buffer.flush();
        assertThat(tail).doesNotContain(forbiddenToken);
        combined.append(tail);
        return combined.toString();
    }
}
