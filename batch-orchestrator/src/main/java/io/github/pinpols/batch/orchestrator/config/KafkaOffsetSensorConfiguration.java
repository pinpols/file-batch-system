package io.github.pinpols.batch.orchestrator.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

import io.github.pinpols.batch.orchestrator.infrastructure.sensor.KafkaOffsetSensorPolicy;

/**
 * KAFKA_OFFSET 传感器装配。
 *
 * <p>显式依赖共享 {@link KafkaAdmin}，让缺少 Admin 连接配置时在启动期失败，而不是让组件扫描静默跳过策略、等到
 * 工作流首次探测才以 “no policy registered” 失败。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "batch.sensor.kafka-offset", name = "enabled", havingValue = "true")
public class KafkaOffsetSensorConfiguration {

    /** 注册 KAFKA_OFFSET 策略；KafkaAdmin 由 BatchKafkaAdminAutoConfiguration 提供。 */
    @Bean
    public KafkaOffsetSensorPolicy kafkaOffsetSensorPolicy(KafkaAdmin kafkaAdmin, SensorProperties props) {
        return new KafkaOffsetSensorPolicy(kafkaAdmin, props);
    }
}
