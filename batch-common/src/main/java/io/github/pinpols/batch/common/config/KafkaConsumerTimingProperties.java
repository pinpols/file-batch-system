package io.github.pinpols.batch.common.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import lombok.Data;

import jakarta.validation.constraints.Min;

/** Kafka consumer 时序与分配策略配置。 */
@Data
@Validated
@ConfigurationProperties(prefix = "spring.kafka.consumer")
public class KafkaConsumerTimingProperties {

    @Min(1000)
    private int maxPollIntervalMs = 300_000;

    private Map<String, String> properties = new LinkedHashMap<>();
}
