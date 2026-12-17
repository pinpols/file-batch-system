package io.github.pinpols.batch.common.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import io.github.pinpols.batch.common.mq.MqMessage;
import io.github.pinpols.batch.common.mq.MqPublishResult;

@DisplayName("共享 Kafka 生产端适配器: 消息编码、Header 透传与分区偏移映射")
class SpringKafkaMqMessagePublisherTest {

    @Test
    @DisplayName("发送 MqMessage 时透传 topic/key/payload/UTF-8 Header 并返回分区与偏移量")
    @SuppressWarnings("unchecked")
    void shouldEncodeRecordAndMapMetadata() throws Exception {
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        RecordMetadata metadata = new RecordMetadata(new TopicPartition("batch.events", 3), 0L, 42, 0L, 0, 0);
        SendResult<String, String> sendResult = mock(SendResult.class);
        when(sendResult.getRecordMetadata()).thenReturn(metadata);
        when(template.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(sendResult));

        SpringKafkaMqMessagePublisher publisher = new SpringKafkaMqMessagePublisher(template);
        MqMessage message = new MqMessage("batch.events", "k-1", "{\"ok\":true}", Map.of("traceId", "t-123"));

        MqPublishResult result = publisher.publish(message).get();

        assertThat(result.partition()).isEqualTo(3);
        assertThat(result.offset()).isEqualTo(42L);
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(captor.capture());
        ProducerRecord<String, String> sent = captor.getValue();
        assertThat(sent.topic()).isEqualTo("batch.events");
        assertThat(sent.key()).isEqualTo("k-1");
        assertThat(sent.value()).isEqualTo("{\"ok\":true}");
        assertThat(new String(sent.headers().lastHeader("traceId").value(), StandardCharsets.UTF_8))
                .isEqualTo("t-123");
    }
}
