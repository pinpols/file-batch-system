package io.github.pinpols.batch.trigger.infrastructure.kafka;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.kafka.BatchKafkaTopicNamespace;
import io.github.pinpols.batch.common.kafka.BatchTopics;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.trigger.application.TriggerLaunchLagQueryPort;
import io.github.pinpols.batch.trigger.config.TriggerOutboxRelayProperties;

import jakarta.annotation.PreDestroy;

/**
 * {@link TriggerLaunchLagQueryPort} 的 Kafka Admin 适配器：复用一个受 Spring 生命周期管理的 AdminClient，
 * 只读 offset 计算 consumer group 积压。
 */
@Component
@RequiredArgsConstructor
public class KafkaTriggerLaunchLagQueryAdapter implements TriggerLaunchLagQueryPort {

    private final KafkaAdmin kafkaAdmin;
    private final TriggerOutboxRelayProperties properties;
    private final BatchKafkaTopicNamespace topicNamespace;
    private final Object adminClientMonitor = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private AdminClient adminClient;

    @Override
    public long sampleLag() throws InterruptedException, ExecutionException, TimeoutException {
        long timeout = properties.getLagQueryTimeoutMillis();
        AdminClient admin = adminClient();
        String consumerGroupId = topicNamespace.consumerGroup(properties.getConsumerGroupId());
        Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(consumerGroupId)
                .partitionsToOffsetAndMetadata()
                .get(timeout, TimeUnit.MILLISECONDS);
        String launchTopic = topicNamespace.topic(BatchTopics.TRIGGER_LAUNCH_V1);
        TopicDescription topic = admin.describeTopics(List.of(launchTopic))
                .allTopicNames()
                .get(timeout, TimeUnit.MILLISECONDS)
                .get(launchTopic);
        if (topic == null) {
            return UNKNOWN_LAG;
        }
        Map<TopicPartition, OffsetSpec> requests = new LinkedHashMap<>();
        topic.partitions()
                .forEach(partition ->
                        requests.put(new TopicPartition(launchTopic, partition.partition()), OffsetSpec.latest()));
        Map<TopicPartition, ListOffsetsResultInfo> endOffsets =
                admin.listOffsets(requests).all().get(timeout, TimeUnit.MILLISECONDS);
        Map<TopicPartition, OffsetSpec> earliestRequests = new LinkedHashMap<>();
        requests.keySet().stream()
                .filter(partition -> !committed.containsKey(partition))
                .forEach(partition -> earliestRequests.put(partition, OffsetSpec.earliest()));
        Map<TopicPartition, ListOffsetsResultInfo> earliestOffsets = EmptyValues.isEmpty(earliestRequests)
                ? Map.<TopicPartition, ListOffsetsResultInfo>of()
                : admin.listOffsets(earliestRequests).all().get(timeout, TimeUnit.MILLISECONDS);
        return sumPartitionLag(committed, endOffsets, earliestOffsets);
    }

    private long sumPartitionLag(
            Map<TopicPartition, OffsetAndMetadata> committed,
            Map<TopicPartition, ListOffsetsResultInfo> endOffsets,
            Map<TopicPartition, ListOffsetsResultInfo> earliestOffsets) {
        long lag = 0L;
        for (Map.Entry<TopicPartition, ListOffsetsResultInfo> entry : endOffsets.entrySet()) {
            OffsetAndMetadata offset = committed.get(entry.getKey());
            long committedOffset =
                    offset == null ? earliestOffsets.get(entry.getKey()).offset() : offset.offset();
            long endOffset = entry.getValue().offset();
            long partitionLag = Math.max(0L, endOffset - committedOffset);
            lag = Math.addExact(lag, partitionLag);
        }
        return lag;
    }

    private AdminClient adminClient() {
        synchronized (adminClientMonitor) {
            if (stopping.get()) {
                throw new IllegalStateException("Trigger launch lag query adapter is stopping");
            }
            if (adminClient == null) {
                adminClient = AdminClient.create(kafkaAdmin.getConfigurationProperties());
            }
            return adminClient;
        }
    }

    @PreDestroy
    void closeAdminClient() {
        stopping.set(true);
        synchronized (adminClientMonitor) {
            if (adminClient != null) {
                adminClient.close(Duration.ZERO);
                adminClient = null;
            }
        }
    }
}
