package io.github.pinpols.batch.orchestrator.infrastructure.sensor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.protocol.Errors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaAdmin;

import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorContext;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorProbeStatus;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorSpecs;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.config.SensorProperties.KafkaTopicGrant;

@ExtendWith(MockitoExtension.class)
@DisplayName("Kafka 偏移传感器的租户授权、剩余等待时间与参数校验")
class KafkaOffsetSensorPolicyTest {

    @Mock
    private KafkaAdmin admin;

    @Mock
    private AdminClient client;

    @Mock
    private KafkaFuture<ListOffsetsResultInfo> offset;

    private SensorProperties authorizedProperties() {
        SensorProperties properties = new SensorProperties();
        properties.setKafkaTopicGrants(List.of(new KafkaTopicGrant("events", Set.of("tenant"))));
        return properties;
    }

    @Test
    @DisplayName("剩余等待时间短于管理端超时时，限制请求和本地等待，避免消耗错误次数")
    void shouldLimitBrokerAndFutureTimeouts_whenWaitExpiresFirst() throws Exception {
        KafkaOffsetSensorPolicy policy = new KafkaOffsetSensorPolicy(() -> client, authorizedProperties());
        TopicPartition partition = new TopicPartition("events", 0);
        ListOffsetsResult response = new ListOffsetsResult(Map.of(partition, offset));
        when(client.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenReturn(response);
        when(offset.get(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new TimeoutException());
        SensorContext context = new SensorContext(
                "tenant",
                1L,
                Map.of("topic", "events", "partition", 0, "minOffset", 1),
                Map.of(),
                Duration.ofSeconds(1),
                null);
        try {
            assertThat(policy.probe(context).status()).isEqualTo(SensorProbeStatus.NOT_YET);
        } finally {
            policy.closeAdminClient();
        }
        ArgumentCaptor<ListOffsetsOptions> request = ArgumentCaptor.forClass(ListOffsetsOptions.class);
        verify(client).listOffsets(anyMap(), request.capture());
        assertThat(request.getValue().timeoutMs()).isBetween(1, 1000);
        ArgumentCaptor<Long> timeout = ArgumentCaptor.forClass(Long.class);
        verify(offset).get(timeout.capture(), eq(TimeUnit.NANOSECONDS));
        assertThat(timeout.getValue()).isBetween(1L, 1_000_000_000L);
    }

    @Test
    @DisplayName("服务端先报超时时，区分剩余等待时间不足与管理端调用故障")
    void shouldCountBrokerTimeoutOnly_whenAdminTimeoutIsShorter() throws Exception {
        KafkaOffsetSensorPolicy policy = new KafkaOffsetSensorPolicy(() -> client, authorizedProperties());
        TopicPartition partition = new TopicPartition("events", 0);
        ListOffsetsResult response = new ListOffsetsResult(Map.of(partition, offset));
        when(client.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenReturn(response);
        when(offset.get(anyLong(), eq(TimeUnit.NANOSECONDS)))
                .thenThrow(new ExecutionException(Errors.REQUEST_TIMED_OUT.exception()));
        Map<String, Object> spec = Map.of("topic", "events", "partition", 0, "minOffset", 1);
        SensorContext nearDeadline = new SensorContext("tenant", 1L, spec, Map.of(), Duration.ofSeconds(1), null);
        SensorContext normal = new SensorContext("tenant", 2L, spec, Map.of(), Duration.ofMinutes(1), null);
        try {
            assertThat(policy.probe(nearDeadline).status()).isEqualTo(SensorProbeStatus.NOT_YET);
            assertThat(policy.probe(normal).status()).isEqualTo(SensorProbeStatus.ERROR);
        } finally {
            policy.closeAdminClient();
        }
    }

    @Test
    @DisplayName("其他租户或已耗尽预算的节点不能接触管理客户端")
    void shouldAvoidAdminAccess_whenTenantDiffersOrBudgetIsExhausted() {
        KafkaOffsetSensorPolicy policy = new KafkaOffsetSensorPolicy(admin, authorizedProperties());
        Map<String, Object> spec = Map.of("topic", "events", "partition", 0, "minOffset", 1);
        SensorContext foreign = new SensorContext("other", 1L, spec, Map.of(), Duration.ofSeconds(5), null);
        SensorContext expired = new SensorContext("tenant", 2L, spec, Map.of(), Duration.ZERO, null);

        assertThat(policy.probe(foreign).errorKey()).isEqualTo("error.workflow.sensor_spec_invalid");
        assertThat(policy.probe(expired).status()).isEqualTo(SensorProbeStatus.NOT_YET);
        verifyNoInteractions(admin);
    }

    @Test
    @DisplayName("未配置授权的历史工作流不允许查询 Kafka 位点")
    void shouldRejectBeforeAdminAccess_whenTopicIsNotGranted() {
        KafkaOffsetSensorPolicy policy = new KafkaOffsetSensorPolicy(admin, new SensorProperties());
        SensorContext context = new SensorContext(
                "ta",
                1L,
                Map.of("topic", "events", "partition", 0, "minOffset", 1),
                Map.of(),
                Duration.ofMinutes(1),
                null);

        assertThat(policy.probe(context).errorKey()).isEqualTo("error.workflow.sensor_spec_invalid");
        verifyNoInteractions(admin);
    }

    @Test
    @DisplayName("负数、超界、小数和过大偏移直接判定配置错误")
    void shouldRejectInvalidNumbersBeforeAccessingKafka() {
        KafkaOffsetSensorPolicy policy = new KafkaOffsetSensorPolicy(admin, authorizedProperties());
        for (Map<String, Object> spec : List.<Map<String, Object>>of(
                Map.of("topic", "events", "partition", -1, "minOffset", 1),
                Map.of("topic", "events", "partition", 4_294_967_296L, "minOffset", 1),
                Map.of("topic", "events", "partition", 1.5, "minOffset", 1),
                Map.of("topic", "events", "partition", 0, "minOffset", -1),
                Map.of("topic", "events", "partition", 0, "minOffset", 1.5),
                Map.of("topic", "events", "partition", 0, "minOffset", new BigInteger("9223372036854775808")))) {
            SensorContext context = new SensorContext("tenant", 1L, spec, Map.of(), Duration.ofMinutes(1), null);
            assertThat(policy.probe(context).status()).as(spec.toString()).isEqualTo(SensorProbeStatus.ERROR);
        }
        verifyNoInteractions(admin);
    }

    @Test
    @DisplayName("整数和整数文本保留精确值, 非整数与溢出不发生截断")
    void shouldParseIntegerValuesExactly() {
        assertThat(SensorSpecs.longValue(Map.of("x", " 9223372036854775807 "), "x"))
                .isEqualTo(Long.MAX_VALUE);
        assertThat(SensorSpecs.longValue(Map.of("x", new BigDecimal("1.0")), "x"))
                .isEqualTo(1L);
        assertThat(SensorSpecs.longValue(Map.of("x", new BigDecimal("1.1")), "x"))
                .isNull();
        assertThat(SensorSpecs.longValue(Map.of("x", Double.POSITIVE_INFINITY), "x"))
                .isNull();
        assertThat(SensorSpecs.intValue(Map.of("x", Integer.MAX_VALUE), "x")).isEqualTo(Integer.MAX_VALUE);
        assertThat(SensorSpecs.intValue(Map.of("x", 4_294_967_296L), "x")).isNull();
    }
}
