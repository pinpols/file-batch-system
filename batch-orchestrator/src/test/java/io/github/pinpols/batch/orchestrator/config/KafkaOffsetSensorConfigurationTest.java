package io.github.pinpols.batch.orchestrator.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.github.pinpols.batch.common.config.BatchKafkaAdminAutoConfiguration;
import io.github.pinpols.batch.common.enums.SensorType;
import io.github.pinpols.batch.orchestrator.application.service.sensor.SensorPolicyRegistry;
import io.github.pinpols.batch.orchestrator.infrastructure.sensor.KafkaOffsetSensorPolicy;

@DisplayName("KAFKA_OFFSET 传感器装配:开关开启时策略真实进入注册表,不再依赖组件扫描条件")
class KafkaOffsetSensorConfigurationTest {

    @Test
    @DisplayName("开关开启且提供 bootstrap-servers 时, 注册表可解析到 KAFKA_OFFSET 策略")
    void shouldRegisterKafkaOffsetPolicy_whenEnabled() {
        contextRunner("true").run(context -> {
            assertThat(context).hasSingleBean(KafkaOffsetSensorPolicy.class);
            assertThat(context.getBean(SensorPolicyRegistry.class).resolve(SensorType.KAFKA_OFFSET))
                    .isInstanceOf(KafkaOffsetSensorPolicy.class);
        });
    }

    @Test
    @DisplayName("绑定多租户主题授权时保留大小写和物理主题全名")
    void shouldBindExactGrants_whenTopicIsShared() {
        contextRunner("true")
                .withPropertyValues(
                        "batch.sensor.kafka-topic-grants[0].topic=ops.Settle.v1",
                        "batch.sensor.kafka-topic-grants[0].tenant-ids[0]=TA",
                        "batch.sensor.kafka-topic-grants[0].tenant-ids[1]=tb")
                .run(context -> {
                    SensorProperties properties = context.getBean(SensorProperties.class);
                    assertThat(properties.allowsKafkaTopic("TA", "ops.Settle.v1"))
                            .isTrue();
                    assertThat(properties.allowsKafkaTopic("tb", "ops.Settle.v1"))
                            .isTrue();
                    assertThat(properties.allowsKafkaTopic("ta", "ops.Settle.v1"))
                            .isFalse();
                    assertThat(properties.allowsKafkaTopic("TA", "ops.settle.v1"))
                            .isFalse();
                });
    }

    @Test
    @DisplayName("授权缺少租户或管理端超时无效时启动失败")
    void shouldRejectInvalidConfiguration_whenGrantOrTimeoutInvalid() {
        contextRunner("true")
                .withPropertyValues("batch.sensor.kafka-topic-grants[0].topic=events")
                .run(context -> assertThat(context).hasFailed());
        contextRunner("true")
                .withPropertyValues("batch.sensor.kafka-admin-timeout=0ms")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("开关关闭时不装配策略, 注册表解析结果为空")
    void shouldNotRegisterKafkaOffsetPolicy_whenDisabled() {
        contextRunner("false").run(context -> {
            assertThat(context).doesNotHaveBean(KafkaOffsetSensorPolicy.class);
            assertThat(context.getBean(SensorPolicyRegistry.class).resolve(SensorType.KAFKA_OFFSET))
                    .isNull();
        });
    }

    private ApplicationContextRunner contextRunner(String enabled) {
        return new ApplicationContextRunner()
                .withUserConfiguration(KafkaOffsetSensorConfiguration.class, BatchKafkaAdminAutoConfiguration.class)
                .withBean(SensorProperties.class, SensorProperties::new)
                .withBean(SensorPolicyRegistry.class)
                .withPropertyValues(
                        "spring.kafka.bootstrap-servers=broker:9092", "batch.sensor.kafka-offset.enabled=" + enabled);
    }
}
