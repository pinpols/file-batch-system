package io.github.pinpols.batch.common.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * 为所有使用 Kafka 的模块提供统一的 {@link KafkaAdmin} bean。
 *
 * <p>背景：各模块之前各自 {@code new KafkaAdmin(Map.of(BOOTSTRAP_SERVERS_CONFIG, ...))}，只带 bootstrap，
 * 遗漏 {@code spring.kafka.properties.*} 中的安全协议 / SASL / SSL；orchestrator 则完全没有 admin bean，导致
 * KAFKA_OFFSET 传感器不装配。这里收敛成一份连接配置，模块自定义 bean 时仍可通过 {@link ConditionalOnMissingBean}
 * 覆盖。
 *
 * <p>不引入 {@code spring-boot-kafka}，避免其 KafkaAutoConfiguration 与本仓自定义 ProducerFactory / ConsumerFactory
 * 产生重复 bean；连接参数仍按 Spring Boot 的 {@code spring.kafka.*} 键名绑定。
 */
@AutoConfiguration
@ConditionalOnClass(KafkaAdmin.class)
@ConditionalOnProperty(prefix = "spring.kafka", name = "bootstrap-servers")
@EnableConfigurationProperties(KafkaConnectionProperties.class)
public class BatchKafkaAdminAutoConfiguration {

    /** 提供带完整连接参数的 KafkaAdmin；使用方显式声明同类型 bean 时自动退让。 */
    @Bean
    @ConditionalOnMissingBean(KafkaAdmin.class)
    public KafkaAdmin kafkaAdmin(KafkaConnectionProperties connectionProperties) {
        return new KafkaAdmin(BatchKafkaClientSupport.adminConfig(connectionProperties));
    }
}
