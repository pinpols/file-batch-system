package io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.ModelRankingResult;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RankedCheckItem;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;

/**
 * 受控 Spring AI 诊断候选排序适配器（AI-H03）。
 *
 * <p>严格遵守只读与最小暴露契约：
 *
 * <ul>
 *   <li>仅接收最小脱敏投影 {@link RedactedDiagnosisProjection}，不接触业务对象、原始日志、工具或数据库；
 *   <li>单次请求最多触发一次模型调用并施加应用层硬超时，不启用工具调用、自动重试或跨供应商故障切换；
 *   <li>严格校验返回 JSON 结构，任何超时、网络异常、非法 JSON 或空列表均安全返回 {@link Optional#empty()}，绝不抛出异常阻断事实卡。
 * </ul>
 */
@Slf4j
public final class SpringAiDiagnosisRankingAdapter implements DiagnosisRankingPort, AutoCloseable {

    public static final String SYSTEM_PROMPT = """
            You are a read-only batch job diagnosis ranking assistant.
            Rank the candidate checks in allowedChecks using ONLY the provided redacted facts, findings, and matchedKnowledgeRefs.
            Constraints:
            - checkId MUST be an exact id from allowedChecks (no duplicates, no invented IDs).
            - evidenceRefs MUST contain ONLY exact id values from facts[].id (where availability != UNAUTHORIZED) or findings[].id, and MUST include all requiredRefs of that check. NEVER put matchedKnowledgeRefs, fact codes, finding codes, or check IDs into evidenceRefs.
            - Keep reason concise (under 20 words). Do not call any tools.
            Return ONLY a single valid JSON object matching this exact schema with no markdown fences or extra text:
            {"rankedChecks":[{"checkId":"...","reason":"...","evidenceRefs":["..."]}]}
            """;

    private static final String DEFAULT_PROVIDER_NAME = "openai-compatible";
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private static final int DEFAULT_MAX_CONCURRENT_RANKINGS = 2;
    private static final long THREAD_KEEP_ALIVE_SECONDS = 60L;

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final ObjectReader payloadReader;
    private final Duration rankingTimeout;
    private final ExecutorService executorService;
    private final boolean ownsExecutor;
    private final String providerName;

    public SpringAiDiagnosisRankingAdapter(ChatClient chatClient, ObjectMapper objectMapper, Duration rankingTimeout) {
        this(chatClient, objectMapper, rankingTimeout, DEFAULT_MAX_CONCURRENT_RANKINGS, DEFAULT_PROVIDER_NAME);
    }

    public SpringAiDiagnosisRankingAdapter(
            ChatClient chatClient, ObjectMapper objectMapper, Duration rankingTimeout, int maxConcurrentRankings) {
        this(chatClient, objectMapper, rankingTimeout, maxConcurrentRankings, DEFAULT_PROVIDER_NAME);
    }

    public SpringAiDiagnosisRankingAdapter(
            ChatClient chatClient,
            ObjectMapper objectMapper,
            Duration rankingTimeout,
            int maxConcurrentRankings,
            String providerName) {
        this(
                chatClient,
                objectMapper,
                rankingTimeout,
                createBoundedExecutor(maxConcurrentRankings),
                true,
                providerName);
    }

    SpringAiDiagnosisRankingAdapter(
            ChatClient chatClient,
            ObjectMapper objectMapper,
            Duration rankingTimeout,
            ExecutorService executorService) {
        this(chatClient, objectMapper, rankingTimeout, executorService, false, DEFAULT_PROVIDER_NAME);
    }

    private SpringAiDiagnosisRankingAdapter(
            ChatClient chatClient,
            ObjectMapper objectMapper,
            Duration rankingTimeout,
            ExecutorService executorService,
            boolean ownsExecutor,
            String providerName) {
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.rankingTimeout = Objects.requireNonNull(rankingTimeout, "rankingTimeout must not be null");
        if (rankingTimeout.isNegative() || rankingTimeout.isZero()) {
            throw new IllegalArgumentException("rankingTimeout must be positive");
        }
        this.executorService = Objects.requireNonNull(executorService, "executorService must not be null");
        this.ownsExecutor = ownsExecutor;
        this.providerName = EmptyValues.hasText(providerName) ? providerName.trim() : DEFAULT_PROVIDER_NAME;
        ObjectReader baseReader = this.objectMapper.readerFor(RankingPayload.class);
        this.payloadReader = baseReader.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @Override
    public Optional<ModelRankingResult> rank(RedactedDiagnosisProjection projection) {
        return rankWithOutcome(projection).result();
    }

    @Override
    public RankingInvocationOutcome rankWithOutcome(RedactedDiagnosisProjection projection) {
        if (projection == null) {
            return RankingInvocationOutcome.notInvoked();
        }
        String userPayload = serializeProjection(projection);
        if (EmptyValues.isBlank(userPayload)) {
            return RankingInvocationOutcome.notInvoked();
        }
        InvocationAttempt attempt = invokeModelWithTimeout(projection.snapshotRef(), userPayload);
        if (!attempt.modelInvoked()) {
            return RankingInvocationOutcome.notInvoked();
        }
        ModelCallOutput output = attempt.output();
        if (output == null || EmptyValues.isBlank(output.content())) {
            return RankingInvocationOutcome.invoked(Optional.empty());
        }
        Optional<ModelRankingResult> parsed =
                parseRankingResponse(projection.snapshotRef(), output.content(), output.usage());
        return RankingInvocationOutcome.invoked(parsed);
    }

    @Override
    public void close() {
        if (ownsExecutor) {
            executorService.shutdownNow();
        }
    }

    private String serializeProjection(RedactedDiagnosisProjection projection) {
        try {
            return objectMapper.writeValueAsString(projection);
        } catch (JsonProcessingException exception) {
            log.warn(
                    "Failed to serialize redacted diagnosis projection snapshotRef={}",
                    projection.snapshotRef(),
                    exception);
            return null;
        }
    }

    private InvocationAttempt invokeModelWithTimeout(String snapshotRef, String userPayload) {
        long timeoutMillis = Math.max(1L, rankingTimeout.toMillis());
        AtomicReference<CallState> callState = new AtomicReference<>(CallState.PREPARING);
        Future<ModelCallOutput> future;
        try {
            future = executorService.submit(() -> executeSingleModelCall(userPayload, callState));
        } catch (RuntimeException exception) {
            log.warn("Failed to schedule diagnosis ranking call snapshotRef={}", snapshotRef, exception);
            return new InvocationAttempt(false, null);
        }
        try {
            ModelCallOutput output = future.get(timeoutMillis, TimeUnit.MILLISECONDS);
            boolean invoked = wasModelInvoked(callState);
            return new InvocationAttempt(invoked, output);
        } catch (TimeoutException exception) {
            // 超时先尝试将 PREPARING 原子置为 CANCELLED，与后台线程进入 INVOKING 严格互斥，避免释放预算后仍发起远程调用。
            callState.compareAndSet(CallState.PREPARING, CallState.CANCELLED);
            future.cancel(true);
            log.warn("Diagnosis ranking model call timed out after {}ms snapshotRef={}", timeoutMillis, snapshotRef);
            boolean invoked = wasModelInvoked(callState);
            return new InvocationAttempt(invoked, null);
        } catch (InterruptedException exception) {
            callState.compareAndSet(CallState.PREPARING, CallState.CANCELLED);
            future.cancel(true);
            Thread.currentThread().interrupt();
            log.warn("Diagnosis ranking model call interrupted snapshotRef={}", snapshotRef);
            boolean invoked = wasModelInvoked(callState);
            return new InvocationAttempt(invoked, null);
        } catch (ExecutionException exception) {
            callState.compareAndSet(CallState.PREPARING, CallState.CANCELLED);
            future.cancel(true);
            log.warn("Diagnosis ranking model call failed snapshotRef={}", snapshotRef, exception.getCause());
            boolean invoked = wasModelInvoked(callState);
            return new InvocationAttempt(invoked, null);
        } catch (RuntimeException exception) {
            callState.compareAndSet(CallState.PREPARING, CallState.CANCELLED);
            future.cancel(true);
            log.warn("Unexpected diagnosis ranking call error snapshotRef={}", snapshotRef, exception);
            boolean invoked = wasModelInvoked(callState);
            return new InvocationAttempt(invoked, null);
        }
    }

    private ModelCallOutput executeSingleModelCall(String userPayload, AtomicReference<CallState> callState) {
        ChatClient.ChatClientRequestSpec requestSpec = chatClient.prompt();
        requestSpec = requestSpec.system(SYSTEM_PROMPT);
        requestSpec = requestSpec.user(userPayload);
        ChatClient.CallResponseSpec responseSpec = requestSpec.call();
        // 仅在请求对象构建完毕且外层尚未超时取消时才进入 INVOKING；若外层已置 CANCELLED，立即中止，绝不发起远程调用。
        if (!callState.compareAndSet(CallState.PREPARING, CallState.INVOKING)) {
            return null;
        }
        try {
            ChatResponse chatResponse = responseSpec.chatResponse();
            if (chatResponse == null) {
                // Spring AI 2.1 CallResponseSpec 不可重复消费，空响应直接返回 null 进入确定性降级，不再二次调用 content()。
                return new ModelCallOutput(null, null);
            }
            String text =
                    chatResponse.getResult() == null || chatResponse.getResult().getOutput() == null
                            ? null
                            : chatResponse.getResult().getOutput().getText();
            ModelRankingResult.RankingUsage usage = extractUsage(chatResponse);
            return new ModelCallOutput(text, usage);
        } finally {
            callState.compareAndSet(CallState.INVOKING, CallState.COMPLETED);
        }
    }

    private static boolean wasModelInvoked(AtomicReference<CallState> callState) {
        CallState state = callState.get();
        return state == CallState.INVOKING || state == CallState.COMPLETED;
    }

    private enum CallState {
        PREPARING,
        INVOKING,
        CANCELLED,
        COMPLETED
    }

    private ModelRankingResult.RankingUsage extractUsage(ChatResponse chatResponse) {
        Usage usage = chatResponse.getMetadata() == null
                ? null
                : chatResponse.getMetadata().getUsage();
        if (usage == null || usage.getPromptTokens() == null || usage.getCompletionTokens() == null) {
            return null;
        }
        return new ModelRankingResult.RankingUsage(providerName, usage.getPromptTokens(), usage.getCompletionTokens());
    }

    private Optional<ModelRankingResult> parseRankingResponse(
            String snapshotRef, String rawResponse, ModelRankingResult.RankingUsage usage) {
        String trimmed = rawResponse.trim();
        RankingPayload payload;
        try {
            payload = payloadReader.readValue(trimmed);
        } catch (JsonProcessingException exception) {
            log.warn("Diagnosis ranking model returned invalid JSON snapshotRef={}", snapshotRef);
            return Optional.empty();
        }
        if (payload == null || EmptyValues.isEmpty(payload.rankedChecks())) {
            return Optional.empty();
        }
        List<RankedCheckItem> orderedChecks =
                new ArrayList<>(payload.rankedChecks().size());
        for (RankedCheckPayload item : payload.rankedChecks()) {
            if (item == null || EmptyValues.isBlank(item.checkId())) {
                return Optional.empty();
            }
            List<String> supportRefs = normalizeEvidenceRefs(item.evidenceRefs());
            if (supportRefs == null) {
                return Optional.empty();
            }
            String checkId = item.checkId().trim();
            orderedChecks.add(new RankedCheckItem(checkId, supportRefs));
        }
        if (EmptyValues.isEmpty(orderedChecks)) {
            return Optional.empty();
        }
        return Optional.of(new ModelRankingResult(snapshotRef, orderedChecks, usage));
    }

    private static List<String> normalizeEvidenceRefs(List<String> rawRefs) {
        if (EmptyValues.isEmpty(rawRefs)) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>(rawRefs.size());
        for (String ref : rawRefs) {
            if (EmptyValues.isBlank(ref)) {
                return null;
            }
            normalized.add(ref.trim());
        }
        return normalized;
    }

    private static ExecutorService createBoundedExecutor(int maxConcurrentRankings) {
        if (maxConcurrentRankings < 1) {
            throw new IllegalArgumentException("maxConcurrentRankings must be at least 1");
        }
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "console-ai-diagnosis-ranking-" + THREAD_COUNTER.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        // 有界执行器 + 零缓冲队列：即使超时调用忽略线程中断继续占用线程，物理并发也严格受限于 maxConcurrentRankings。
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                maxConcurrentRankings,
                maxConcurrentRankings,
                THREAD_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private record InvocationAttempt(boolean modelInvoked, ModelCallOutput output) {}

    private record ModelCallOutput(String content, ModelRankingResult.RankingUsage usage) {}

    private record RankingPayload(List<RankedCheckPayload> rankedChecks) {}

    private record RankedCheckPayload(String checkId, String reason, List<String> evidenceRefs) {}
}
