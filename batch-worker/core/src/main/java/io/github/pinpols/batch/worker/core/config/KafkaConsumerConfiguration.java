package io.github.pinpols.batch.worker.core.config;

import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchKafkaClientSupport;
import io.github.pinpols.batch.common.config.BatchKafkaProducerProperties;
import io.github.pinpols.batch.common.config.BatchKafkaProducerSupport;
import io.github.pinpols.batch.common.config.KafkaConnectionProperties;
import io.micrometer.observation.ObservationRegistry;

@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
@EnableConfigurationProperties({
    BatchKafkaProducerProperties.class,
    WorkerBatchClaimProperties.class,
    WorkerKafkaProperties.class,
    KafkaConnectionProperties.class
})
public class KafkaConsumerConfiguration {

    private final WorkerKafkaProperties kafkaProperties;

    // worker → orchestrator REPORT 路径 producer:统一走全局 spring.kafka.producer.* 调优
    // (acks=all / 幂等 / max.in.flight / delivery & request 超时 / buffer.memory / max.block 背压)。
    // 之前 hand-build 缺 buffer.memory & max.block.ms,broker 抖动时 send() 可能在 buffer 满后久阻塞;
    // 收敛到 BatchKafkaProducerSupport 后与 orchestrator / trigger 同源,消除三处漂移。
    @Bean
    public ProducerFactory<String, String> kafkaProducerFactory(
            BatchKafkaProducerProperties kafkaProducerProperties, KafkaConnectionProperties connectionProperties) {
        Map<String, Object> producerConfig = BatchKafkaProducerSupport.stringProducerConfig(
                kafkaProperties.getBootstrapServers(), connectionProperties.getProperties(), kafkaProducerProperties);
        return new DefaultKafkaProducerFactory<>(producerConfig);
    }

    @Bean
    public KafkaTemplate<String, String> kafkaTemplate(
            ProducerFactory<String, String> kafkaProducerFactory, ObservationRegistry observationRegistry) {
        KafkaTemplate<String, String> template = new KafkaTemplate<>(kafkaProducerFactory);
        template.setObservationEnabled(true);
        template.setObservationRegistry(observationRegistry);
        return template;
    }

    @Bean
    public ConsumerFactory<String, String> kafkaConsumerFactory(KafkaConnectionProperties connectionProperties) {
        // 基础配置带 bootstrap、String 反序列化器与 spring.kafka.properties.*(安全协议 / SASL / SSL);
        // worker 专属的拉取、offset 与 metadata 参数在此之上覆盖。
        Map<String, Object> properties = BatchKafkaClientSupport.stringConsumerConfig(
                kafkaProperties.getBootstrapServers(), connectionProperties.getProperties());
        WorkerKafkaProperties.Consumer consumer = kafkaProperties.getConsumer();
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, consumer.getAutoOffsetReset());
        properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, consumer.getMaxPollRecords());
        properties.put(ConsumerConfig.FETCH_MIN_BYTES_CONFIG, consumer.getFetchMinSize());
        properties.put(ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, consumer.getFetchMaxWait());
        properties.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, consumer.getMaxPollIntervalMs());
        // Kafka 要求 connections.max.idle.ms > max.poll.interval.ms，否则 rebalance 期间 coordinator 连接可能被关闭。
        // 显式配置更高值时保留；缺省或过低时抬到不低于 30 分钟且严格大于 max.poll.interval.ms 的安全下限。
        long minimumIdleMs = Math.max((long) consumer.getMaxPollIntervalMs() + 60_000L, 1_800_000L);
        Object configuredIdleMs = properties.get(ConsumerConfig.CONNECTIONS_MAX_IDLE_MS_CONFIG);
        long effectiveIdleMs = minimumIdleMs;
        if (configuredIdleMs != null) {
            String rawIdleMs = String.valueOf(configuredIdleMs).trim();
            long parsedIdleMs = Long.parseLong(rawIdleMs);
            effectiveIdleMs = Math.max(minimumIdleMs, parsedIdleMs);
        }
        properties.put(ConsumerConfig.CONNECTIONS_MAX_IDLE_MS_CONFIG, effectiveIdleMs);
        properties.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, consumer.getMetadataMaxAgeMs());
        // 单条与批量监听都使用 MANUAL_IMMEDIATE，必须禁用自动提交；公共 spring.kafka.properties.*
        // 可能误带 enable.auto.commit=true，这里在合并后强制覆盖，避免监听容器启动期被 Spring Kafka 拒绝。
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        return new DefaultKafkaConsumerFactory<>(properties);
    }

    @Bean(name = "kafkaListenerContainerFactory")
    public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> kafkaConsumerFactory, ObservationRegistry observationRegistry) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(kafkaConsumerFactory);
        int requestedConcurrency = kafkaProperties.getListener().getConcurrency();
        int listenerConcurrency = Math.max(1, requestedConcurrency);
        factory.setConcurrency(listenerConcurrency);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        factory.getContainerProperties().setObservationEnabled(true);
        factory.getContainerProperties().setObservationRegistry(observationRegistry);
        return factory;
    }

    /**
     * ADR-046 P2 切片 2.3c:批量 listener container factory(setBatchListener=true)。 子类的批量
     * {@code @KafkaListener}(仅 {@code batch.worker.batch-claim.enabled=true} 时 autoStartup)用它, 一次
     * poll 收 List&lt;String&gt; payload 交 {@code doConsumeBatch}。同 MANUAL_IMMEDIATE ack(整批一次确认)。
     */
    @Bean(name = "batchKafkaListenerContainerFactory")
    public ConcurrentKafkaListenerContainerFactory<String, String> batchKafkaListenerContainerFactory(
            ConsumerFactory<String, String> kafkaConsumerFactory,
            ObservationRegistry observationRegistry,
            WorkerBatchClaimProperties batchClaimProperties,
            WorkerConcurrencyProperties concurrencyProperties) {
        validateBatchBackpressureConfiguration(batchClaimProperties, concurrencyProperties);
        ConcurrentKafkaListenerContainerFactory<String, String> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(kafkaConsumerFactory);
        int requestedConcurrency = kafkaProperties.getListener().getConcurrency();
        int listenerConcurrency = Math.max(1, requestedConcurrency);
        factory.setConcurrency(listenerConcurrency);
        factory.setBatchListener(true);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);
        factory.getContainerProperties().setObservationEnabled(true);
        factory.getContainerProperties().setObservationRegistry(observationRegistry);
        return factory;
    }

    private void validateBatchBackpressureConfiguration(
            WorkerBatchClaimProperties batchClaimProperties, WorkerConcurrencyProperties concurrencyProperties) {
        if (!batchClaimProperties.isEnabled()) {
            return;
        }
        int maxConcurrentTasks = concurrencyProperties.getMaxConcurrentTasks();
        int listenerConcurrency = kafkaProperties.getListener().getConcurrency();
        int maxPollRecords = kafkaProperties.getConsumer().getMaxPollRecords();
        int effectiveListenerConcurrency = Math.max(1, listenerConcurrency);
        long requiredPermits = (long) Math.max(1, maxPollRecords) * effectiveListenerConcurrency;
        if (requiredPermits <= maxConcurrentTasks) {
            return;
        }
        throw new IllegalStateException("batch.worker.batch-claim.enabled=true requires "
                + WorkerRuntimeConfiguration.MAX_CONCURRENT_TASKS_PROPERTY
                + " "
                + ">= spring.kafka.listener.concurrency * spring.kafka.consumer.max-poll-records; got "
                + "listener-concurrency="
                + effectiveListenerConcurrency
                + ", max-poll-records="
                + maxPollRecords
                + ", max-concurrent-tasks="
                + maxConcurrentTasks
                + ", required-permits="
                + requiredPermits);
    }
}
