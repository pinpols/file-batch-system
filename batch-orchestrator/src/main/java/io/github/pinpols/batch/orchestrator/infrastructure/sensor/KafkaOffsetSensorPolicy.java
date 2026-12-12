package io.github.pinpols.batch.orchestrator.infrastructure.sensor;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.protocol.Errors;
import org.springframework.kafka.core.KafkaAdmin;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.SensorType;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorContext;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorPolicy;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorProbeResult;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorSpecs;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;

import jakarta.annotation.PreDestroy;

/**
 * KAFKA_OFFSET sensor：等待指定 topic-partition 的 endOffset &gt;= minOffset。
 *
 * <p>sensor_spec：
 *
 * <pre>{@code
 * {
 *   "topic":     "upstream.settle.v1",  // 必填
 *   "partition": 0,                     // 必填
 *   "minOffset": 123456                 // 必填
 * }
 * }</pre>
 *
 * <p>output：{@code currentOffset / topicPartition}。
 *
 * <p>不消费消息：使用 AdminClient.listOffsets(LATEST) 仅读 LEO（log-end-offset），无 group/commit 副作用。
 *
 * <p>由 {@code KafkaOffsetSensorConfiguration} 在开关开启时显式装配，构造参数必须注入共享 {@link KafkaAdmin}；
 * 不再使用组件扫描 + {@code @ConditionalOnBean}，避免自动配置 bean 尚未注册时策略被静默漏装。
 */
@Slf4j
public class KafkaOffsetSensorPolicy implements SensorPolicy {

    private final Supplier<AdminClient> adminClientFactory;
    private final SensorProperties props;
    private final Object adminClientMonitor = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private AdminClient adminClient;

    public KafkaOffsetSensorPolicy(KafkaAdmin kafkaAdmin, SensorProperties props) {
        this(() -> AdminClient.create(kafkaAdmin.getConfigurationProperties()), props);
    }

    KafkaOffsetSensorPolicy(Supplier<AdminClient> adminClientFactory, SensorProperties props) {
        this.adminClientFactory = adminClientFactory;
        this.props = props;
    }

    @Override
    public SensorType type() {
        return SensorType.KAFKA_OFFSET;
    }

    @Override
    public SensorProbeResult probe(SensorContext ctx) {
        Map<String, Object> spec = ctx.sensorSpec();
        String topic = spec != null && spec.get("topic") instanceof String name ? name : null;
        Integer partition = SensorSpecs.intValue(spec, "partition");
        Long minOffset = SensorSpecs.longValue(spec, "minOffset");
        boolean kafkaOffsetTargetIsIncomplete =
                !EmptyValues.hasText(topic) || partition == null || partition < 0 || minOffset == null || minOffset < 0;
        if (kafkaOffsetTargetIsIncomplete) {
            return SensorProbeResult.error(
                    "error.workflow.sensor_spec_invalid",
                    List.of("KAFKA_OFFSET", "topic and non-negative integer partition/minOffset required"));
        }

        // 历史快照可能早于本次授权变更，执行时按工作流所属租户重新核对。
        if (!props.allowsKafkaTopic(ctx.tenantId(), topic)) {
            return SensorProbeResult.error(
                    "error.workflow.sensor_spec_invalid", List.of("KAFKA_OFFSET", "topic not allowed for tenant"));
        }

        Duration adminTimeout = props.getKafkaAdminTimeout();
        Duration remaining = ctx.timeRemaining();
        boolean limitedByWait = remaining != null && remaining.compareTo(adminTimeout) <= 0;
        Duration budget = limitedByWait ? remaining : adminTimeout;
        if (budget.toMillis() <= 0) {
            return SensorProbeResult.notYet();
        }
        TopicPartition tp = new TopicPartition(topic, partition);
        try {
            long endOffset = latestOffset(tp, budget);
            if (endOffset >= minOffset) {
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("currentOffset", endOffset);
                output.put("topicPartition", topic + "-" + partition);
                return SensorProbeResult.matched(output);
            }
            return SensorProbeResult.notYet();
        } catch (TimeoutException ex) {
            // WAIT 的最后一次短探测不消耗故障重试次数，超时动作由状态机统一决定。
            if (limitedByWait) {
                return SensorProbeResult.notYet();
            }
            log.warn("KAFKA_OFFSET admin timeout topic={} partition={}", topic, partition);
            return SensorProbeResult.error(
                    "error.workflow.sensor_probe_failed", List.of("KAFKA_OFFSET", "admin timeout"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn(
                    "KAFKA_OFFSET probe error topic={} partition={} err={}",
                    topic,
                    partition,
                    SwallowedExceptionLogger.summary(e));
            return sensorFailure(e);
        } catch (ExecutionException e) {
            // Broker 可能先于本地 Future 的等待上限返回请求超时。
            if (limitedByWait && Errors.forException(e.getCause()) == Errors.REQUEST_TIMED_OUT) {
                return SensorProbeResult.notYet();
            }
            log.warn(
                    "KAFKA_OFFSET probe error topic={} partition={} err={}",
                    topic,
                    partition,
                    SwallowedExceptionLogger.summary(e));
            return sensorFailure(e);
        } catch (Exception e) {
            log.warn("KAFKA_OFFSET unexpected error topic={} err={}", topic, SwallowedExceptionLogger.summary(e));
            return sensorFailure(e);
        }
    }

    private long latestOffset(TopicPartition partition, Duration budget)
            throws InterruptedException, ExecutionException, TimeoutException {
        // 首次创建客户端、提交请求和等待结果共享同一个预算，不能各自重新计时。
        long deadline = System.nanoTime() + budget.toNanos();
        AdminClient client = adminClient();
        long timeoutMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (timeoutMs <= 0) {
            throw new TimeoutException();
        }
        ListOffsetsOptions options = new ListOffsetsOptions().timeoutMs(Math.toIntExact(timeoutMs));
        ListOffsetsResult result = client.listOffsets(Map.of(partition, OffsetSpec.latest()), options);
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0) {
            throw new TimeoutException();
        }
        return result.partitionResult(partition)
                .get(remainingNanos, TimeUnit.NANOSECONDS)
                .offset();
    }

    private static SensorProbeResult sensorFailure(Exception error) {
        String errorDetail =
                Objects.requireNonNullElse(error.getMessage(), error.getClass().getSimpleName());
        List<String> messageArguments = List.of("KAFKA_OFFSET", errorDetail);
        return SensorProbeResult.error("error.workflow.sensor_probe_failed", messageArguments);
    }

    private AdminClient adminClient() {
        synchronized (adminClientMonitor) {
            if (stopping.get()) {
                throw new IllegalStateException("Kafka offset sensor is stopping");
            }
            if (adminClient == null) {
                adminClient = adminClientFactory.get();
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
