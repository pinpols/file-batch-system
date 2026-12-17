package io.github.pinpols.batch.trigger.infrastructure.mq;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.kafka.SpringKafkaMqMessagePublisher;

/** Trigger MQ 发布适配器，复用 {@link SpringKafkaMqMessagePublisher} 共享实现。 */
@Component("triggerMqMessagePublisher")
public class KafkaMqMessagePublisher extends SpringKafkaMqMessagePublisher {

    public KafkaMqMessagePublisher(@Qualifier("triggerKafkaTemplate") KafkaTemplate<String, String> kafkaTemplate) {
        super(kafkaTemplate);
    }
}
