package io.github.pinpols.batch.trigger.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

import io.github.pinpols.batch.common.config.BatchKafkaAdminAutoConfiguration;
import io.micrometer.observation.ObservationRegistry;

@DisplayName("Trigger Kafka 生产者配置:脱离 Spring Boot Kafka 自动配置也能装配可用的生产端与 Admin 基础设施")
class TriggerKafkaProducerConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TriggerKafkaProducerConfiguration.class, BatchKafkaAdminAutoConfiguration.class)
            .withBean(ObservationRegistry.class, () -> ObservationRegistry.NOOP)
            .withPropertyValues(
                    TriggerKafkaProducerConfiguration.BOOTSTRAP_SERVERS_KEY + "=broker:9092",
                    "spring.kafka.properties.security.protocol=SASL_SSL",
                    "spring.kafka.properties.sasl.mechanism=PLAIN");

    @Test
    @DisplayName("只提供 bootstrap-servers 时,容器唯一装配 ProducerFactory、KafkaTemplate 与沿用该地址的 KafkaAdmin")
    void producerAndAdmin_areCreatedWithoutKafkaAutoConfiguration() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ProducerFactory.class);
            assertThat(context).hasSingleBean(KafkaTemplate.class);
            assertThat(context).hasSingleBean(KafkaAdmin.class);
            assertThat(context.getBean(KafkaAdmin.class).getConfigurationProperties())
                    .containsEntry(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, "broker:9092")
                    .containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.mechanism", "PLAIN");
        });
    }

    @Test
    @DisplayName("生产者配置合并 spring.kafka.properties.* 公共连接参数,trigger 专属 max.block.ms 仍覆盖")
    void producerConfig_mergesCommonPropertiesAndModuleOverrides() {
        contextRunner.run(context -> {
            @SuppressWarnings("unchecked")
            ProducerFactory<String, String> producerFactory =
                    context.getBean("triggerKafkaProducerFactory", ProducerFactory.class);
            assertThat(producerFactory.getConfigurationProperties())
                    .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "broker:9092")
                    .containsEntry("security.protocol", "SASL_SSL")
                    .containsEntry("sasl.mechanism", "PLAIN")
                    .containsKey(ProducerConfig.MAX_BLOCK_MS_CONFIG);
        });
    }
}
