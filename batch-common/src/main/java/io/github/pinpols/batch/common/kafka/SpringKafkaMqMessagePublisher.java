package io.github.pinpols.batch.common.kafka;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import io.github.pinpols.batch.common.mq.MqMessage;
import io.github.pinpols.batch.common.mq.MqMessagePublisher;
import io.github.pinpols.batch.common.mq.MqPublishResult;

/**
 * 共享 Kafka 生产端适配器（B3 端口收敛）：统一承载 {@link MqMessage} → {@link ProducerRecord} 编码、UTF-8 Header 透传与
 * {@link RecordMetadata} 结果映射，各模块只需按自身 {@link KafkaTemplate} 装配即可，避免三份重复实现漂移。
 */
public class SpringKafkaMqMessagePublisher implements MqMessagePublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;

    public SpringKafkaMqMessagePublisher(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public CompletableFuture<MqPublishResult> publish(MqMessage message) {
        ProducerRecord<String, String> producerRecord =
                new ProducerRecord<>(message.topic(), message.key(), message.payload());
        message.headers().forEach((name, value) -> {
            if (value != null) {
                Headers headers = producerRecord.headers();
                byte[] headerValue = value.getBytes(StandardCharsets.UTF_8);
                headers.add(new RecordHeader(name, headerValue));
            }
        });
        CompletableFuture<SendResult<String, String>> sendFuture =
                kafkaTemplate.send(producerRecord).toCompletableFuture();
        return sendFuture.thenApply(result -> {
            RecordMetadata metadata = result.getRecordMetadata();
            return new MqPublishResult(metadata.partition(), metadata.offset());
        });
    }
}
