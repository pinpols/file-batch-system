package io.github.pinpols.batch.worker.core.infrastructure;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.kafka.SpringKafkaMqMessagePublisher;

/** Worker MQ 发布适配器，复用 {@link SpringKafkaMqMessagePublisher} 共享实现。 */
@Component("workerMqMessagePublisher")
public class KafkaMqMessagePublisher extends SpringKafkaMqMessagePublisher {

    public KafkaMqMessagePublisher(KafkaTemplate<String, String> kafkaTemplate) {
        super(kafkaTemplate);
    }
}
