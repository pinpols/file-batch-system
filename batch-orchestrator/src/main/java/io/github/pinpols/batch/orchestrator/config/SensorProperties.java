package io.github.pinpols.batch.orchestrator.config;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import lombok.Data;

import io.github.pinpols.batch.common.utils.EmptyValues;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

/** ADR-028 Sensor SPI 配置：HTTP / DB / Kafka 探测的安全边界与超时。 */
@Data
@Validated
@ConfigurationProperties(prefix = "batch.sensor")
public class SensorProperties {

    /** SensorPollScheduler 总开关；false 时不调度，仅 SPI bean 可被人工/测试调用。 */
    private boolean enabled = true;

    /** SensorPollScheduler 周期；默认 10s（轮询所有 RUNNING WAIT 节点）。 */
    private Duration scanInterval = Duration.ofSeconds(10);

    /** HTTP_POLL 单次请求超时；默认 10s。 */
    private Duration httpRequestTimeout = Duration.ofSeconds(10);

    /** HTTP_POLL 连接池最大连接数；默认 100。 */
    private int httpMaxConnections = 100;

    /** DB_ROW_EXISTS 允许访问的 schema 白名单（lower-case 比较）。默认仅 biz。 */
    private List<String> dbAllowedSchemas = List.of("biz");

    /** DB_ROW_EXISTS 单条 SQL 最大执行时长；默认 5s。 */
    private Duration dbQueryTimeout = Duration.ofSeconds(5);

    /** 部署侧按物理主题显式授权，保留主题和租户标识的大小写。空列表拒绝全部位点探测。 */
    private List<@Valid KafkaTopicGrant> kafkaTopicGrants = List.of();

    public record KafkaTopicGrant(
            @NotBlank String topic, @NotEmpty Set<@NotBlank String> tenantIds) {}

    public boolean allowsKafkaTopic(String tenantId, String topic) {
        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(topic)) {
            return false;
        }
        return kafkaTopicGrants.stream()
                .anyMatch(grant ->
                        topic.equals(grant.topic()) && grant.tenantIds().contains(tenantId));
    }

    /** Kafka admin 调用超时；默认 5s。 */
    private Duration kafkaAdminTimeout = Duration.ofSeconds(5);

    @AssertTrue(message = "Kafka admin timeout must fit a positive millisecond timeout")
    public boolean isKafkaAdminTimeoutValid() {
        return kafkaAdminTimeout != null
                && kafkaAdminTimeout.compareTo(Duration.ofMillis(1)) >= 0
                && kafkaAdminTimeout.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0;
    }
}
