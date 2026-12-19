package io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.AllowedCheck;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFinding;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;

@DisplayName("受控 Spring AI 诊断排序适配器测试: 严格 JSON 解析、超时取消与异常安全降级")
class SpringAiDiagnosisRankingAdapterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("模型返回合法 JSON 时解析为 ModelRankingResult 且仅发起单次模型调用")
    void shouldParseValidJsonResponseIntoModelRankingResult() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        String jsonPayload = """
                {
                  "rankedChecks": [
                    {
                      "checkId": "C2",
                      "reason": "outbox backlog directly explains stuck dispatch",
                      "evidenceRefs": ["F1", "E1"]
                    },
                    {
                      "checkId": "C1",
                      "reason": "secondary route verification",
                      "evidenceRefs": ["E1"]
                    }
                  ]
                }
                """;
        when(responseSpec.chatResponse()).thenReturn(chatResponseOf(jsonPayload));

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofSeconds(2))) {
            Optional<ModelRankingResult> result = adapter.rank(sampleProjection());

            assertThat(result).isPresent();
            ModelRankingResult ranking = result.get();
            assertThat(ranking.snapshotRef()).isEqualTo("S1");
            assertThat(ranking.orderedChecks())
                    .containsExactly(
                            new RankedCheckItem("C2", List.of("F1", "E1")), new RankedCheckItem("C1", List.of("E1")));
            verify(chatClient, times(1)).prompt();
            verify(requestSpec, times(1)).call();
        }
    }

    @Test
    @DisplayName("系统提示词显式约束 evidenceRefs 仅限 facts[].id / findings[].id 且禁止写入知识或检查项 ID")
    void shouldConstrainEvidenceRefsToSnapshotFactAndFindingIdsInSystemPrompt() {
        assertThat(SpringAiDiagnosisRankingAdapter.SYSTEM_PROMPT)
                .contains("facts[].id")
                .contains("findings[].id")
                .contains("requiredRefs")
                .contains("NEVER put matchedKnowledgeRefs");
    }

    @Test
    @DisplayName("模型返回非法 JSON 或空排序列表时安全返回 empty 且不抛异常")
    void shouldReturnEmptyWhenModelReturnsInvalidJsonOrEmptyList() {
        ChatClient invalidJsonClient = mockClientReturning("not a json payload");
        ChatClient emptyListClient = mockClientReturning("{\"rankedChecks\":[]}");
        ChatClient blankCheckIdClient = mockClientReturning(
                "{\"rankedChecks\":[{\"checkId\":\" \",\"reason\":\"x\",\"evidenceRefs\":[\"E1\"]}]}");

        try (SpringAiDiagnosisRankingAdapter invalidAdapter =
                        new SpringAiDiagnosisRankingAdapter(invalidJsonClient, objectMapper, Duration.ofSeconds(2));
                SpringAiDiagnosisRankingAdapter emptyAdapter =
                        new SpringAiDiagnosisRankingAdapter(emptyListClient, objectMapper, Duration.ofSeconds(2));
                SpringAiDiagnosisRankingAdapter blankIdAdapter =
                        new SpringAiDiagnosisRankingAdapter(blankCheckIdClient, objectMapper, Duration.ofSeconds(2))) {
            assertThat(invalidAdapter.rank(sampleProjection())).isEmpty();
            assertThat(emptyAdapter.rank(sampleProjection())).isEmpty();
            assertThat(blankIdAdapter.rank(sampleProjection())).isEmpty();
        }
    }

    @Test
    @DisplayName("模型调用超过硬超时时立即取消并安全返回 empty")
    void shouldReturnEmptyWhenModelCallTimesOut() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        CountDownLatch blocker = new CountDownLatch(1);

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenAnswer(invocation -> {
            blocker.await(5, TimeUnit.SECONDS);
            return chatResponseOf(
                    "{\"rankedChecks\":[{\"checkId\":\"C1\",\"reason\":\"late\",\"evidenceRefs\":[\"E1\"]}]}");
        });

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofMillis(120))) {
            Optional<ModelRankingResult> result = adapter.rank(sampleProjection());

            assertThat(result).isEmpty();
        } finally {
            blocker.countDown();
        }
    }

    @Test
    @DisplayName("模型调用抛出网络或运行时异常时安全捕获并返回 empty")
    void shouldReturnEmptyWhenModelCallThrowsRuntimeException() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenThrow(new IllegalStateException("upstream connection reset"));

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofSeconds(2))) {
            Optional<ModelRankingResult> result = adapter.rank(sampleProjection());

            assertThat(result).isEmpty();
        }
    }

    @Test
    @DisplayName("超时调用忽略中断继续占线程时, 有界执行器仍严格限制实际峰值并发不超过 maxConcurrentRankings")
    void shouldEnforceHardConcurrencyCapWhenTimedOutCallIgnoresInterrupt() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        CountDownLatch releaseSlowCall = new CountDownLatch(1);

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
            try {
                // 模拟忽略线程中断的底层阻塞 HTTP 调用
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(400);
                while (releaseSlowCall.getCount() > 0 && System.nanoTime() < deadline) {
                    try {
                        releaseSlowCall.await(50, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        // 故意吞掉中断以复现不响应中断的底层客户端
                    }
                }
                return chatResponseOf(
                        "{\"rankedChecks\":[{\"checkId\":\"C1\",\"reason\":\"slow\",\"evidenceRefs\":[\"E1\"]}]}");
            } finally {
                active.decrementAndGet();
            }
        });

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofMillis(100), 1)) {
            assertThat(adapter.rank(sampleProjection())).isEmpty();
            // 第一次调用虽已超时，但底层仍在占线程；第二次调用应被有界线程池直接拒绝，峰值并发恒为 1
            assertThat(adapter.rank(sampleProjection())).isEmpty();
            assertThat(peak.get()).isEqualTo(1);
        } finally {
            releaseSlowCall.countDown();
        }
    }

    @Test
    @DisplayName("模型返回完整 ChatResponse 时提取实测 Usage，空投影时回报 modelInvoked=false")
    void shouldExtractMeasuredUsageFromChatResponseAndMarkNullProjectionNotInvoked() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);

        String jsonPayload = "{\"rankedChecks\":[{\"checkId\":\"C1\",\"reason\":\"ok\",\"evidenceRefs\":[\"E1\"]}]}";
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(120, 30, 150))
                .build();
        ChatResponse chatResponse =
                new ChatResponse(List.of(new Generation(new AssistantMessage(jsonPayload))), metadata);
        when(responseSpec.chatResponse()).thenReturn(chatResponse);

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofSeconds(2), 1, "openai")) {
            assertThat(adapter.rankWithOutcome(null).modelInvoked()).isFalse();

            var outcome = adapter.rankWithOutcome(sampleProjection());
            assertThat(outcome.modelInvoked()).isTrue();
            assertThat(outcome.result()).isPresent();
            ModelRankingResult.RankingUsage usage = outcome.result().get().usage();
            assertThat(usage).isEqualTo(new ModelRankingResult.RankingUsage("openai", 120, 30));
        }
    }

    @Test
    @DisplayName("模型客户端本地请求构建阶段直接抛异常时回报 modelInvoked=false，避免未外发仍扣费")
    void shouldMarkModelNotInvokedWhenLocalPromptSetupFailsBeforeRemoteCall() {
        ChatClient chatClient = mock(ChatClient.class);
        when(chatClient.prompt()).thenThrow(new IllegalStateException("local client misconfigured"));

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofSeconds(2), 1, "openai")) {
            var outcome = adapter.rankWithOutcome(sampleProjection());
            assertThat(outcome.modelInvoked()).isFalse();
            assertThat(outcome.result()).isEmpty();
        }
    }

    @Test
    @DisplayName("R1: 请求构造阶段阻塞导致外层超时取消后，后台线程恢复时绝不发起远程模型调用")
    void shouldNeverInvokeRemoteChatResponseAfterTimeoutCancelsDuringPreparation() throws Exception {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        CountDownLatch enteredBuild = new CountDownLatch(1);
        CountDownLatch releaseBuild = new CountDownLatch(1);
        CountDownLatch workerDone = new CountDownLatch(1);
        AtomicInteger remoteCalls = new AtomicInteger(0);

        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenAnswer(invocation -> {
            enteredBuild.countDown();
            try {
                releaseBuild.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // 模拟忽略中断并在外层超时返回后继续向下执行
            } finally {
                workerDone.countDown();
            }
            return responseSpec;
        });
        when(responseSpec.chatResponse()).thenAnswer(invocation -> {
            remoteCalls.incrementAndGet();
            return chatResponseOf(
                    "{\"rankedChecks\":[{\"checkId\":\"C1\",\"reason\":\"late\",\"evidenceRefs\":[\"E1\"]}]}");
        });

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(chatClient, objectMapper, Duration.ofMillis(80), 1, "openai")) {
            var outcome = adapter.rankWithOutcome(sampleProjection());
            assertThat(enteredBuild.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(outcome.modelInvoked()).isFalse();
            assertThat(outcome.result()).isEmpty();
            releaseBuild.countDown();
            assertThat(workerDone.await(2, TimeUnit.SECONDS)).isTrue();
            // 给后台线程短暂时间走完 CAS 分支
            Thread.sleep(50L);
            assertThat(remoteCalls.get()).isZero();
        }
    }

    @Test
    @DisplayName("R4: 真实 Spring AI ChatClient 收到空 ChatResponse 时直接确定性降级，不重复消费调用链")
    void shouldDegradeCleanlyOnNullChatResponseWithRealChatClient() {
        AtomicInteger modelCalls = new AtomicInteger(0);
        ChatModel emptyModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                modelCalls.incrementAndGet();
                return null;
            }
        };
        ChatClient realClient = ChatClient.builder(emptyModel).build();

        try (SpringAiDiagnosisRankingAdapter adapter =
                new SpringAiDiagnosisRankingAdapter(realClient, objectMapper, Duration.ofSeconds(2), 1, "openai")) {
            var outcome = adapter.rankWithOutcome(sampleProjection());
            assertThat(outcome.modelInvoked()).isTrue();
            assertThat(outcome.result()).isEmpty();
            assertThat(modelCalls.get()).isEqualTo(1);
        }
    }

    private static ChatResponse chatResponseOf(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    private static ChatClient mockClientReturning(String content) {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec responseSpec = mock(ChatClient.CallResponseSpec.class);
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenReturn(chatResponseOf(content));
        return chatClient;
    }

    private static RedactedDiagnosisProjection sampleProjection() {
        RedactedDiagnosisProjection.ProjectedFact fact =
                new RedactedDiagnosisProjection.ProjectedFact("E1", "GROUP_ONLINE", FactAvailability.KNOWN, "0");
        EvidenceFinding finding = new EvidenceFinding("F1", "NO_ONLINE_WORKER_FOR_GROUP", List.of("E1"), true);
        AllowedCheck check1 = new AllowedCheck("C1", "CHECK_ELIGIBLE_ROUTES", List.of("E1"), false);
        AllowedCheck check2 = new AllowedCheck("C2", "CHECK_OUTBOX_BACKLOG", List.of("F1"), false);
        return new RedactedDiagnosisProjection(
                "1",
                DiagnosisScenario.JOB_STUCK,
                "S1",
                List.of(fact),
                List.of(finding),
                List.of(check1, check2),
                List.of("KB-001"));
    }
}
