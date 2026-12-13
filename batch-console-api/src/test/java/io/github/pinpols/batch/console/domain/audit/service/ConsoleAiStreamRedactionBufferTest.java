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
    @DisplayName("敏感串跨 2 帧与 3 帧拆分且总长小于窗口时，append 期间不输出，flush 一次性脱敏")
    void shouldBufferShortSplitSecretUntilFlush() {
        ConsoleAiStreamRedactionBuffer twoFrame = new ConsoleAiStreamRedactionBuffer();
        assertThat(twoFrame.append("Bearer sec")).isEmpty();
        assertThat(twoFrame.append("ret_token_123456")).isEmpty();
        assertThat(twoFrame.flush()).isEqualTo(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);

        ConsoleAiStreamRedactionBuffer threeFrame = new ConsoleAiStreamRedactionBuffer();
        assertThat(threeFrame.append("pass")).isEmpty();
        assertThat(threeFrame.append("word=Top")).isEmpty();
        assertThat(threeFrame.append("Secret!99")).isEmpty();
        assertThat(threeFrame.flush()).isEqualTo("password=" + ConsoleAiSensitiveDataRedactor.REDACTED_SECRET);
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
        String bodyLine1 = "SYNTHETIC_PEM_BODY_LINE_ONE_" + "AAAA".repeat(8);
        String bodyLine2 = "SYNTHETIC_PEM_BODY_LINE_TWO_" + "BBBB".repeat(8) + "==";
        String pemStart = String.join(" ", "-----BEGIN", "PRIVATE KEY-----");
        String pemEnd = String.join(" ", "-----END", "PRIVATE KEY-----");
        String keyBlock = pemStart + "\n" + (bodyLine1 + "\n").repeat(30) + bodyLine2 + "\n" + pemEnd;
        String suffix = "\n请尽快轮换该凭据。";
        String full = prefix + keyBlock + suffix;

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
        String rsaPemStart = String.join(" ", "-----BEGIN", "RSA PRIVATE KEY-----");
        String genericPemStart = String.join(" ", "-----BEGIN", "PRIVATE KEY-----");
        ConsoleAiStreamRedactionBuffer flushBuffer = new ConsoleAiStreamRedactionBuffer();
        String first = flushBuffer.append("前缀 " + rsaPemStart + "\n");
        String second = flushBuffer.append("UnclosedSyntheticKeyBodyLineOne1234567890\n".repeat(10));
        String flushed = flushBuffer.flush();

        assertThat(first + second + flushed)
                .contains("前缀 ")
                .contains(ConsoleAiSensitiveDataRedactor.REDACTED_SECRET)
                .doesNotContain("UnclosedSyntheticKeyBodyLineOne");

        ConsoleAiStreamRedactionBuffer cancelBuffer = new ConsoleAiStreamRedactionBuffer();
        cancelBuffer.append(genericPemStart + "\nCancelledSecretBody999999");
        cancelBuffer.discard();
        assertThat(cancelBuffer.flush()).isEmpty();
    }
}
