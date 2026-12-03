package io.github.pinpols.batch.trigger.infrastructure.mq;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.LaunchEnvelope;
import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.mq.MqMessage;
import io.github.pinpols.batch.common.mq.MqMessagePublisher;
import io.github.pinpols.batch.common.mq.MqPublishResult;
import io.github.pinpols.batch.common.observability.OtelTracePropagation;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.trigger.application.TriggerEventPublisher;
import io.github.pinpols.batch.trigger.config.TriggerKafkaProperties;
import io.opentelemetry.context.Scope;

/**
 * ADR-010 Stage 4: {@link TriggerEventPublisher} 的 Kafka 实现。
 *
 * <p>relay 以批为单位异步发起发送，再等该批 Kafka ACK；producer 因此可以复用其内置的请求合并与 connection in-flight
 * 能力，而不会把每条消息的 broker RTT 串行化。
 *
 * <p>ADR-010 固化路径，无条件实例化（2026-05-02 同步 HTTP 路径已删除）。
 */
@Component
@Slf4j
public class KafkaTriggerEventPublisher implements TriggerEventPublisher {

    private static final String HEADER_TRACE_ID = CommonConstants.DEFAULT_TRACE_ID_HEADER;
    private static final String HEADER_TENANT_ID = CommonConstants.DEFAULT_TENANT_ID_HEADER;
    private static final String HEADER_ENVELOPE_VERSION = "X-Envelope-Version";

    private final MqMessagePublisher mqMessagePublisher;
    private final TriggerKafkaProperties kafkaProperties;

    public KafkaTriggerEventPublisher(
            @Qualifier("triggerMqMessagePublisher") MqMessagePublisher mqMessagePublisher,
            TriggerKafkaProperties kafkaProperties) {
        this.mqMessagePublisher = mqMessagePublisher;
        this.kafkaProperties = kafkaProperties;
    }

    @Override
    public CompletableFuture<PublishResult> publishAsync(
            String topic, String messageKey, LaunchEnvelope envelope, String traceId) {
        if (envelope == null) {
            return CompletableFuture.completedFuture(PublishResult.fail("envelope or launchRequest is null"));
        }
        LaunchRequest launchRequest = envelope.launchRequest();
        if (launchRequest == null) {
            return CompletableFuture.completedFuture(PublishResult.fail("envelope or launchRequest is null"));
        }
        String payload;
        try {
            payload = JsonUtils.toJson(envelope);
        } catch (RuntimeException ex) {
            log.error(
                    "KafkaTriggerEventPublisher failed to serialize envelope: tenantId={} requestId={}",
                    launchRequest.tenantId(),
                    launchRequest.requestId(),
                    ex);
            String failureMessage = "serialize envelope: " + ex.getMessage();
            PublishResult failure = PublishResult.fail(failureMessage);
            return CompletableFuture.completedFuture(failure);
        }
        Map<String, String> headers = publishHeaders(launchRequest, envelope, traceId);
        return sendEnvelope(topic, messageKey, envelope, payload, headers);
    }

    private Map<String, String> publishHeaders(LaunchRequest launchRequest, LaunchEnvelope envelope, String traceId) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (EmptyValues.isNotBlank(traceId)) {
            headers.put(HEADER_TRACE_ID, traceId);
        }
        if (launchRequest.tenantId() != null) {
            headers.put(HEADER_TENANT_ID, launchRequest.tenantId());
        }
        headers.put(HEADER_ENVELOPE_VERSION, String.valueOf(envelope.envelopeVersion()));
        return headers;
    }

    private CompletableFuture<PublishResult> sendEnvelope(
            String topic, String messageKey, LaunchEnvelope envelope, String payload, Map<String, String> headers) {
        try {
            CompletableFuture<MqPublishResult> sendFuture;
            try (Scope ignored = OtelTracePropagation.restore(envelope.traceContext())) {
                sendFuture = mqMessagePublisher.publish(new MqMessage(topic, messageKey, payload, headers));
            }
            int sendTimeoutSeconds = kafkaProperties.getSendTimeoutSeconds();
            CompletableFuture<MqPublishResult> timedFuture = sendFuture.orTimeout(sendTimeoutSeconds, TimeUnit.SECONDS);
            return timedFuture.handle((result, throwable) -> toPublishResult(topic, messageKey, result, throwable));
        } catch (RuntimeException ex) {
            // KafkaProducer.send() 在 ensureValidRecordSize / SerializationException 等校验失败时
            // 同步抛 RuntimeException,绕过上面 ExecutionException catch。补 broad catch 避免 outbox
            // 卡 PUBLISHING attempt=0 永远不进 retry/GIVE_UP 路径(A2 agent 发现的真因)。
            log.error(
                    "kafka publish failed synchronously (will retry until GIVE_UP):" + " topic={} messageKey={}",
                    topic,
                    messageKey,
                    ex);
            String failureMessage = "kafka send sync: " + ex.getMessage();
            PublishResult failure = PublishResult.fail(failureMessage);
            return CompletableFuture.completedFuture(failure);
        }
    }

    @Override
    public PublishResult publish(String topic, String messageKey, LaunchEnvelope envelope, String traceId) {
        return publishAsync(topic, messageKey, envelope, traceId).join();
    }

    private PublishResult toPublishResult(
            String topic, String messageKey, MqPublishResult result, Throwable throwable) {
        if (throwable == null) {
            log.debug(
                    "KafkaTriggerEventPublisher published successfully: topic={} key={} partition={} offset={}",
                    topic,
                    messageKey,
                    result.partition(),
                    result.offset());
            return PublishResult.ok();
        }
        Throwable cause = unwrapCompletionException(throwable);
        if (cause instanceof TimeoutException) {
            return PublishResult.fail("kafka send timeout " + kafkaProperties.getSendTimeoutSeconds() + "s");
        }
        log.error("kafka publish failed (will retry until GIVE_UP): topic={} messageKey={}", topic, messageKey, cause);
        return PublishResult.fail("kafka send: " + cause.getMessage());
    }

    private static Throwable unwrapCompletionException(Throwable throwable) {
        if (throwable instanceof CompletionException && throwable.getCause() != null) {
            return throwable.getCause();
        }
        return throwable;
    }
}
