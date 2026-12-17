package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicRetryableException;
import com.anthropic.errors.AnthropicServiceException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIRetryableException;
import com.openai.errors.OpenAIServiceException;

import lombok.Builder;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.ConsoleAiTools;
import io.github.pinpols.batch.console.config.ConsoleAiClients;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService.StreamObserver;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiStreamRedactionBuffer;

import reactor.core.publisher.Flux;

/**
 * 控制台 AI 模型调用、流式消费与主备容错协作者。
 *
 * <p>从 {@link DefaultConsoleAiApplicationService} 拆离模型传输与超时/降级切换职责。
 */
final class ConsoleAiProviderCaller {

    private final ConsoleAiProperties aiProperties;
    private final ExecutorService modelCallExecutor;

    ConsoleAiProviderCaller(ConsoleAiProperties aiProperties, ExecutorService modelCallExecutor) {
        this.aiProperties = aiProperties;
        this.modelCallExecutor = modelCallExecutor;
    }

    /**
     * 应用层硬超时:把 blocking 的 SDK 调用丢到有界线程池,{@code Future.get(timeout)} 封顶等待时间。 超时 / provider 卡死 → 抛异常由上层
     * catch 转优雅降级,Tomcat 线程最多等 {@code requestTimeout}。
     */
    ModelCallResult callModel(
            ConsoleAiClients providers,
            String systemPrompt,
            String promptPayload,
            List<ConsoleAiAttachmentUseCase.ImageContent> images,
            ConsoleAiTools tools,
            StreamObserver observer)
            throws InterruptedException, ExecutionException, TimeoutException {
        long timeoutMillis = Math.max(1, aiProperties.getRequestTimeout().toMillis());
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long primaryBudget = providers.fallback() == null ? timeoutMillis : Math.max(1, timeoutMillis / 2);
        try {
            ConsoleAiClients.ProviderClient primaryProvider = providers.primary();
            long primaryDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(primaryBudget);
            long effectivePrimaryDeadlineNanos = Math.min(deadlineNanos, primaryDeadlineNanos);
            ProviderInvocation providerInvocation = ProviderInvocation.builder()
                    .provider(primaryProvider)
                    .systemPrompt(systemPrompt)
                    .promptPayload(promptPayload)
                    .images(images)
                    .tools(tools)
                    .observer(observer)
                    .deadlineNanos(effectivePrimaryDeadlineNanos)
                    .build();
            return callProvider(providerInvocation);
        } catch (InterruptedException | ExecutionException | TimeoutException | RuntimeException primaryFailure) {
            if (!shouldFallback(providers, images, observer, primaryFailure, deadlineNanos)) {
                throw primaryFailure;
            }
            if (tools != null) {
                tools.resetTelemetry();
            }
            try {
                ProviderInvocation providerInvocation = ProviderInvocation.builder()
                        .provider(providers.fallback())
                        .systemPrompt(systemPrompt)
                        .promptPayload(promptPayload)
                        .images(images)
                        .tools(tools)
                        .observer(observer)
                        .deadlineNanos(deadlineNanos)
                        .build();
                return callProvider(providerInvocation);
            } catch (InterruptedException | ExecutionException | TimeoutException | RuntimeException fallbackFailure) {
                fallbackFailure.addSuppressed(primaryFailure);
                throw fallbackFailure;
            }
        }
    }

    private boolean shouldFallback(
            ConsoleAiClients providers,
            List<ConsoleAiAttachmentUseCase.ImageContent> images,
            StreamObserver observer,
            Exception primaryFailure,
            long deadlineNanos) {
        if (providers.fallback() == null) {
            return false;
        }
        if (EmptyValues.isNotEmpty(images) && !providers.fallback().imageInput()) {
            return false;
        }
        if (observer != null && (observer.isCancelled() || observer.hasEmitted())) {
            return false;
        }
        if (!isFallbackEligible(primaryFailure) || Thread.currentThread().isInterrupted()) {
            return false;
        }
        return deadlineNanos - System.nanoTime() > 0;
    }

    private ModelCallResult callProvider(ProviderInvocation invocation)
            throws InterruptedException, ExecutionException, TimeoutException {
        ConsoleAiClients.ProviderClient provider = invocation.provider();
        String systemPrompt = invocation.systemPrompt();
        String promptPayload = invocation.promptPayload();
        List<ConsoleAiAttachmentUseCase.ImageContent> images = invocation.images();
        ConsoleAiTools tools = invocation.tools();
        StreamObserver observer = invocation.observer();
        long deadlineNanos = invocation.deadlineNanos();

        ChatClient.ChatClientRequestSpec spec = provider.client().prompt();
        spec = spec.system(systemPrompt);
        if (EmptyValues.isEmpty(images)) {
            spec = spec.user(promptPayload);
        } else {
            if (!provider.imageInput()) {
                throw new IllegalStateException("image input not enabled for model");
            }
            Media[] media = images.stream()
                    .map(image -> {
                        Media.Builder mediaBuilder = Media.builder();
                        String mediaType = image.mediaType();
                        MimeType parsedMediaType = MimeTypeUtils.parseMimeType(mediaType);
                        mediaBuilder.mimeType(parsedMediaType);
                        byte[] imageBytes = image.bytes();
                        return mediaBuilder.data(imageBytes).build();
                    })
                    .toArray(Media[]::new);
            spec = spec.user(user -> user.text(promptPayload).media(media));
        }
        ChatOptions.Builder<?> chatOptionsBuilder = ChatOptions.builder();
        int maxCompletionTokens = Math.max(1, aiProperties.getMaxCompletionTokens());
        ChatOptions.Builder<?> requestOptions = chatOptionsBuilder.maxTokens(maxCompletionTokens);
        spec = spec.options(requestOptions);
        if (tools != null) {
            spec = spec.tools(tools);
        }
        ChatClient.ChatClientRequestSpec requestSpec = spec;
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
            throw new TimeoutException("AI provider request deadline exceeded");
        }
        long timeoutMillis = Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
        Future<ChatResponse> future = modelCallExecutor.submit(
                () -> observer == null ? requestSpec.call().chatResponse() : streamResponse(requestSpec, observer));
        try {
            ChatResponse response = future.get(timeoutMillis, TimeUnit.MILLISECONDS);
            return new ModelCallResult(response, provider);
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException | TimeoutException exception) {
            future.cancel(true);
            throw exception;
        }
    }

    private ChatResponse streamResponse(ChatClient.ChatClientRequestSpec requestSpec, StreamObserver observer) {
        StringBuilder answer = new StringBuilder();
        ConsoleAiStreamRedactionBuffer redactionBuffer = new ConsoleAiStreamRedactionBuffer();
        AtomicReference<ChatResponseMetadata> metadata = new AtomicReference<>();
        Flux<ChatResponse> chunks = requestSpec.stream().chatResponse().takeUntilOther(observer.cancellationSignal());
        chunks.doOnNext(chunk -> {
                    if (observer.isCancelled()) {
                        throw new CancellationException("AI stream cancelled");
                    }
                    if (chunk.getMetadata() != null && chunk.getMetadata().getUsage() != null) {
                        metadata.set(chunk.getMetadata());
                    }
                    String delta = extractContent(chunk);
                    if (EmptyValues.isNotEmpty(delta) && answer.length() < aiProperties.getMaxResponseLength()) {
                        String safeDelta = redactionBuffer.append(delta);
                        emitBoundedDelta(answer, safeDelta, observer);
                    }
                })
                .blockLast();
        if (observer.isCancelled()) {
            throw new CancellationException("AI stream cancelled");
        }
        String remainingTail = redactionBuffer.flush();
        emitBoundedDelta(answer, remainingTail, observer);
        if (observer.isCancelled()) {
            throw new CancellationException("AI stream cancelled");
        }
        String completedAnswer = answer.toString();
        AssistantMessage assistantMessage = new AssistantMessage(completedAnswer);
        Generation generation = new Generation(assistantMessage);
        List<Generation> generations = List.of(generation);
        return new ChatResponse(generations, metadata.get());
    }

    private void emitBoundedDelta(StringBuilder answer, String delta, StreamObserver observer) {
        if (EmptyValues.isEmpty(delta) || answer.length() >= aiProperties.getMaxResponseLength()) {
            return;
        }
        int remaining = aiProperties.getMaxResponseLength() - answer.length();
        String boundedDelta = delta.substring(0, Math.min(delta.length(), remaining));
        answer.append(boundedDelta);
        observer.onDelta(boundedDelta);
    }

    private static boolean isFallbackEligible(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException || cause instanceof CancellationException) {
                return false;
            }
            if (cause instanceof OpenAIServiceException openAiFailure) {
                return isRetryableStatus(openAiFailure.statusCode());
            }
            if (cause instanceof AnthropicServiceException anthropicFailure) {
                return isRetryableStatus(anthropicFailure.statusCode());
            }
            if (cause instanceof RestClientResponseException responseFailure) {
                return isRetryableStatus(responseFailure.getStatusCode().value());
            }
            if (isRetryableProviderTransportFailure(cause) || isTransientTransportFailure(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode == 401 || statusCode == 429 || statusCode >= 500;
    }

    private static boolean isRetryableProviderTransportFailure(Throwable failure) {
        return failure instanceof OpenAIRetryableException
                || failure instanceof OpenAIIoException
                || failure instanceof AnthropicRetryableException
                || failure instanceof AnthropicIoException;
    }

    private static boolean isTransientTransportFailure(Throwable failure) {
        return failure instanceof ResourceAccessException
                || failure instanceof IOException
                || failure instanceof TimeoutException;
    }

    static String resolveModelName(ChatResponse response, ConsoleAiClients.ProviderClient provider) {
        String model = Optional.ofNullable(response)
                .map(ChatResponse::getMetadata)
                .map(ChatResponseMetadata::getModel)
                .orElse(null);
        return provider.provider() + ":" + (EmptyValues.hasText(model) ? model : "unknown");
    }

    static String extractContent(ChatResponse chatResponse) {
        return Optional.ofNullable(chatResponse)
                .map(ChatResponse::getResult)
                .map(Generation::getOutput)
                .map(AssistantMessage::getText)
                .orElse("");
    }

    record ModelCallResult(ChatResponse response, ConsoleAiClients.ProviderClient provider) {}

    @Builder
    private record ProviderInvocation(
            ConsoleAiClients.ProviderClient provider,
            String systemPrompt,
            String promptPayload,
            List<ConsoleAiAttachmentUseCase.ImageContent> images,
            ConsoleAiTools tools,
            StreamObserver observer,
            long deadlineNanos) {

        @Override
        public String toString() {
            return "ProviderInvocation[provider=" + provider + "]";
        }
    }
}
