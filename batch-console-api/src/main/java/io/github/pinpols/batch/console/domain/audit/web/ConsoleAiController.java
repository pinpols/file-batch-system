package io.github.pinpols.batch.console.domain.audit.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.request.auth.AiChatRequest;
import io.github.pinpols.batch.console.config.ConsoleAiProperties;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService.PreparedStream;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiAttachmentUseCase;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiImageApplicationService;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiImageApplicationService.ConsoleAiCapabilities;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiStreamRegistry;
import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiStreamRegistry.Registration;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiChatResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiAuthorizationService;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.github.pinpols.batch.console.support.web.Idempotent;

import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** 控制台 AI 对话 REST（Spring AI）。 */
@RestController
@Validated
@RequestMapping("/api/console/ai")
@RequiredArgsConstructor
@Idempotent
public class ConsoleAiController {

    /** 流式对话线程池的最大并发线程数；SynchronousQueue 不排队，超出即拒绝。 */
    private static final int STREAM_MAX_THREADS = 16;

    /** 流式对话空闲线程的回收秒数。 */
    private static final long STREAM_KEEP_ALIVE_SECONDS = 60L;

    /** SSE 超时比模型请求超时多留的毫秒数，让模型请求超时先于 SSE 连接超时发生。 */
    private static final int SSE_TIMEOUT_MARGIN_MILLIS = 10_000;

    private final ConsoleAiApplicationService applicationService;
    private final ConsoleResponseFactory responseFactory;
    private final ConsoleAiAuthorizationService authorizationService;
    private final ConsoleRequestMetadataResolver metadataResolver;
    private final ConsoleAiProperties aiProperties;
    private final ConsoleAiImageApplicationService imageService;
    private final ConsoleAiStreamRegistry streamRegistry;
    private final ExecutorService streamExecutor = new ThreadPoolExecutor(
            0, STREAM_MAX_THREADS, STREAM_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "console-ai-stream");
                thread.setDaemon(true);
                return thread;
            });

    @PreDestroy
    void shutdownStreamExecutor() {
        streamExecutor.shutdownNow();
    }

    @GetMapping("/capabilities")
    public CommonResponse<ConsoleAiCapabilities> capabilities() {
        authorizationService.assertAllowed();
        ConsoleAiCapabilities capabilities = imageService.capabilities();
        if (capabilities.imageInput() && !authorizationService.isImageUploadAllowed()) {
            capabilities = new ConsoleAiCapabilities(
                    false, capabilities.maxImages(), capabilities.maxImageBytes(), capabilities.maxTotalBytes());
        }
        return responseFactory.success(capabilities);
    }

    /** 只读获取单篇内置知识库 Markdown 文档（用于前端参考来源点击渲染查阅）。 */
    @GetMapping("/knowledge/{source}")
    public CommonResponse<ConsoleAiApplicationService.KnowledgeDocument> knowledgeDocument(
            @PathVariable String source) {
        authorizationService.assertAllowed();
        return responseFactory.success(applicationService.knowledgeDocument(source));
    }

    @PostMapping(value = "/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CommonResponse<ConsoleAiAttachmentUseCase.AttachmentView> uploadAttachment(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @RequestParam UUID clientAttachmentId,
            @RequestParam("file") MultipartFile file)
            throws IOException {
        authorizationService.assertImageUploadAllowed();
        ConsoleAiAttachmentUseCase.AttachmentView attachment = imageService.upload(clientAttachmentId, file);
        return responseFactory.success(attachment);
    }

    @GetMapping("/attachments/by-client-id/{clientAttachmentId}")
    public CommonResponse<ConsoleAiAttachmentUseCase.AttachmentView> attachmentStatus(
            @PathVariable UUID clientAttachmentId) {
        authorizationService.assertAllowed();
        ConsoleAiAttachmentUseCase.AttachmentView attachment = imageService.status(clientAttachmentId);
        return responseFactory.success(attachment);
    }

    @GetMapping("/attachments/{id}/content")
    public ResponseEntity<byte[]> attachmentContent(@PathVariable UUID id) {
        authorizationService.assertAllowed();
        ConsoleAiAttachmentUseCase.ImageContent image = imageService.content(id);
        ResponseEntity.BodyBuilder responseBuilder = ResponseEntity.ok();
        responseBuilder.cacheControl(CacheControl.noStore());
        responseBuilder.header("X-Content-Type-Options", "nosniff");
        String mediaTypeValue = image.mediaType();
        MediaType mediaType = MediaType.parseMediaType(mediaTypeValue);
        responseBuilder.contentType(mediaType);
        byte[] content = image.bytes();
        return responseBuilder.body(content);
    }

    @DeleteMapping("/attachments/{id}")
    public CommonResponse<Void> deleteAttachment(@PathVariable UUID id) {
        authorizationService.assertAllowed();
        imageService.deleteDraft(id);
        return responseFactory.success(null);
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(
            @RequestHeader(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER) String idempotencyKey,
            @Valid @RequestBody AiChatRequest request) {
        authorizationService.assertAllowed();
        PreparedStream prepared = applicationService.prepareStream(request, idempotencyKey);
        String requestId = prepared.requestId();
        Locale requestLocale = LocaleContextHolder.getLocale();
        SecurityContext requestSecurityContext = SecurityContextHolder.getContext();
        long configuredRequestTimeoutMillis = aiProperties.getRequestTimeout().toMillis();
        long minimumRequestTimeoutMillis = Math.max(1, configuredRequestTimeoutMillis);
        long timeout = minimumRequestTimeoutMillis + SSE_TIMEOUT_MARGIN_MILLIS;
        SseEmitter emitter = new SseEmitter(timeout);
        ActiveStream active = new ActiveStream(emitter);
        Registration registration = streamRegistry.register(requestId, active::cancel);
        emitter.onTimeout(active::cancel);
        emitter.onError(error -> active.cancel());
        emitter.onCompletion(active::cancel);
        try {
            streamExecutor.execute(() -> {
                LocaleContextHolder.setLocale(requestLocale);
                SecurityContextHolder.setContext(requestSecurityContext);
                try {
                    sendStreamResult(prepared, active, requestId);
                } catch (CancellationException ignored) {
                    // 客户端已停止；服务仍须结算并审计本轮请求。
                } catch (Exception exception) {
                    sendStreamFailure(active, exception);
                } finally {
                    SecurityContextHolder.clearContext();
                    finishStream(active, registration, requestId, emitter);
                }
            });
        } catch (RejectedExecutionException exception) {
            streamRegistry.remove(requestId, registration);
            throw BizException.of(ResultCode.SERVICE_UNAVAILABLE, "error.ai.assistant_not_configured");
        }
        return emitter;
    }

    private void sendStreamResult(PreparedStream prepared, ActiveStream active, String requestId) throws IOException {
        active.send("started", Map.of("requestId", requestId));
        AiChatResponse result = prepared.execute(active);
        if (!active.isCancelled()) {
            active.send("completed", result);
        }
    }

    private void sendStreamFailure(ActiveStream active, Exception exception) {
        if (!active.isCancelled()) {
            try {
                String code = exception instanceof BizException bizException
                        ? bizException.getCode().code()
                        : "STREAM_FAILED";
                active.send("failed", Map.of("code", code));
            } catch (IOException | UncheckedIOException ignored) {
                active.cancel();
            }
        }
    }

    private void finishStream(ActiveStream active, Registration registration, String requestId, SseEmitter emitter) {
        LocaleContextHolder.resetLocaleContext();
        active.finished.set(true);
        streamRegistry.remove(requestId, registration);
        emitter.complete();
    }

    @PostMapping("/chat/stream/{requestId}/cancel")
    public CommonResponse<Void> cancelChatStream(@PathVariable String requestId) {
        authorizationService.assertAllowed();
        streamRegistry.cancel(requestId);
        return responseFactory.success(null);
    }

    private static final class ActiveStream implements ConsoleAiApplicationService.StreamObserver {
        private final SseEmitter emitter;
        private final Sinks.Empty<Void> cancellation = Sinks.empty();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean emitted = new AtomicBoolean();
        private final AtomicBoolean finished = new AtomicBoolean();

        private ActiveStream(SseEmitter emitter) {
            this.emitter = emitter;
        }

        private synchronized void send(String event, Object payload) throws IOException {
            emitter.send(SseEmitter.event().name(event).data(payload));
        }

        @Override
        public void onStatus(ConsoleAiApplicationService.StreamStatus status) {
            if (isCancelled() || status == null) {
                return;
            }
            Map<String, String> payload = new LinkedHashMap<>();
            payload.put("phase", status.phase());
            payload.put("step", status.step());
            if (status.targetType() != null) {
                payload.put("targetType", status.targetType());
            }
            if (status.targetId() != null) {
                payload.put("targetId", status.targetId());
            }
            try {
                send("status", payload);
            } catch (IOException exception) {
                cancel();
                throw new UncheckedIOException(exception);
            }
        }

        @Override
        public void onDelta(String text) {
            if (isCancelled()) throw new CancellationException("AI stream cancelled");
            try {
                send("delta", Map.of("text", text));
                emitted.set(true);
            } catch (IOException exception) {
                cancel();
                throw new UncheckedIOException(exception);
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
        }

        @Override
        public boolean hasEmitted() {
            return emitted.get();
        }

        @Override
        public Mono<Void> cancellationSignal() {
            return cancellation.asMono();
        }

        private void cancel() {
            if (!finished.get() && cancelled.compareAndSet(false, true)) {
                cancellation.tryEmitEmpty();
            }
        }
    }

    @GetMapping("/conversations")
    public CommonResponse<List<ConsoleAiApplicationService.ConversationSummary>> conversations(
            @RequestParam(defaultValue = "20") int limit) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        String tenantId = metadata.tenantId();
        String operatorId = metadata.operatorId();
        List<ConsoleAiApplicationService.ConversationSummary> conversations =
                applicationService.conversations(tenantId, operatorId, limit);
        return responseFactory.success(conversations);
    }

    @GetMapping("/conversations/page")
    public CommonResponse<PageResponse<ConsoleAiApplicationService.ConversationSummary>> conversationPage(
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        String tenantId = metadata.tenantId();
        String operatorId = metadata.operatorId();
        PageResponse<ConsoleAiApplicationService.ConversationSummary> page =
                applicationService.conversationPage(tenantId, operatorId, cursor, limit);
        return responseFactory.success(page);
    }

    @GetMapping("/conversations/{conversationId}/turns")
    public CommonResponse<List<ConsoleAiApplicationService.TurnSummary>> turns(
            @PathVariable String conversationId,
            @RequestParam(required = false) Long beforeTurnNo,
            @RequestParam(defaultValue = "50") int limit) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        String tenantId = metadata.tenantId();
        String operatorId = metadata.operatorId();
        List<ConsoleAiApplicationService.TurnSummary> turns =
                applicationService.turns(tenantId, operatorId, conversationId, beforeTurnNo, limit);
        return responseFactory.success(turns);
    }

    @GetMapping("/turns/by-client-id/{clientTurnId}")
    public CommonResponse<ConsoleAiApplicationService.ClientTurnSummary> turnStatus(@PathVariable UUID clientTurnId) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        String tenantId = metadata.tenantId();
        String operatorId = metadata.operatorId();
        ConsoleAiApplicationService.ClientTurnSummary turn =
                applicationService.turnByClientId(tenantId, operatorId, clientTurnId);
        return responseFactory.success(turn);
    }

    @DeleteMapping("/conversations/{conversationId}")
    public CommonResponse<Void> deleteConversation(@PathVariable String conversationId) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        applicationService.deleteConversation(metadata.tenantId(), metadata.operatorId(), conversationId);
        return responseFactory.success(null);
    }

    public record CreateShareRequest(Integer expireDays) {}

    @PostMapping("/conversations/{conversationId}/shares")
    public CommonResponse<ConsoleAiApplicationService.ConversationShareSummary> createShare(
            @PathVariable String conversationId, @RequestBody(required = false) CreateShareRequest request) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        Integer expireDays = request == null ? null : request.expireDays();
        ConsoleAiApplicationService.ConversationShareSummary share =
                applicationService.createShare(metadata.tenantId(), metadata.operatorId(), conversationId, expireDays);
        return responseFactory.success(share);
    }

    @GetMapping("/conversations/{conversationId}/shares")
    public CommonResponse<List<ConsoleAiApplicationService.ConversationShareSummary>> listShares(
            @PathVariable String conversationId) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        List<ConsoleAiApplicationService.ConversationShareSummary> shares =
                applicationService.listShares(metadata.tenantId(), metadata.operatorId(), conversationId);
        return responseFactory.success(shares);
    }

    @DeleteMapping("/conversations/{conversationId}/shares/{shareToken}")
    public CommonResponse<Void> revokeShare(@PathVariable String conversationId, @PathVariable String shareToken) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        applicationService.revokeShare(metadata.tenantId(), metadata.operatorId(), conversationId, shareToken);
        return responseFactory.success(null);
    }

    @GetMapping("/shares/{shareToken}")
    public CommonResponse<ConsoleAiApplicationService.SharedConversationDetail> sharedConversation(
            @PathVariable String shareToken) {
        authorizationService.assertAllowed();
        ConsoleRequestMetadata metadata = metadataResolver.current();
        ConsoleAiApplicationService.SharedConversationDetail detail =
                applicationService.sharedConversation(metadata.tenantId(), shareToken);
        return responseFactory.success(detail);
    }

    @GetMapping("/cost-summary")
    public CommonResponse<ConsoleAiApplicationService.AiCostSummary> costSummary(
            @RequestParam(required = false) String month) {
        authorizationService.assertAllowed();
        YearMonth billingMonth;
        try {
            billingMonth = EmptyValues.isBlank(month) ? YearMonth.now(ZoneOffset.UTC) : YearMonth.parse(month);
        } catch (DateTimeParseException exception) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
        ConsoleRequestMetadata metadata = metadataResolver.current();
        String tenantId = metadata.tenantId();
        ConsoleAiApplicationService.AiCostSummary summary = applicationService.costSummary(tenantId, billingMonth);
        return responseFactory.success(summary);
    }
}
