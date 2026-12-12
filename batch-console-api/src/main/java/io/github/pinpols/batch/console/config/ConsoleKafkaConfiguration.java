package io.github.pinpols.batch.console.config;

import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;

import io.github.pinpols.batch.common.config.BatchKafkaClientSupport;
import io.github.pinpols.batch.common.config.KafkaConnectionProperties;

@Configuration(proxyBeanMethods = false)
@EnableKafka
@EnableConfigurationProperties(KafkaConnectionProperties.class)
/** 配置 Console 侧 Kafka 消费与序列化约定。 */
class ConsoleKafkaConfiguration {

    /** 终端通知消费者单次 poll 最多取回的记录数。 */
    private static final int TERMINAL_NOTIFICATION_MAX_POLL_RECORDS = 50;

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, String> terminalNotificationKafkaFactory(
            KafkaConnectionProperties connectionProperties,
            @Value("${spring.kafka.listener.auto-startup:true}") boolean autoStartup) {
        Map<String, Object> consumerConfig = BatchKafkaClientSupport.stringConsumerConfig(connectionProperties);
        consumerConfig.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        consumerConfig.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerConfig.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, TERMINAL_NOTIFICATION_MAX_POLL_RECORDS);
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(consumerConfig));
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        factory.setAutoStartup(autoStartup);
        return factory;
    }
}
