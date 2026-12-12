package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Kafka 客户端连接配置:公共连接参数合并到 Admin 与 String consumer 基础配置")
class BatchKafkaClientSupportTest {

    @Test
    @DisplayName("连接配置及管理端配置的字符串表示均不包含凭据")
    void shouldOmitCredentials_whenRenderingConnectionProperties() {
        KafkaConnectionProperties connection = new KafkaConnectionProperties();
        connection.getProperties().put("sasl.jaas.config", "common-placeholder");
        connection.getAdmin().getProperties().put("ssl.key.password", "admin-placeholder");

        BatchKafkaProducerProperties producer = new BatchKafkaProducerProperties();
        producer.getProperties().put("sasl.jaas.config", "producer-placeholder");
        assertThat(producer.toString()).doesNotContain("producer-placeholder");
        assertThat(connection.toString()).doesNotContain("common-placeholder", "admin-placeholder");
        assertThat(connection.getAdmin().toString()).doesNotContain("admin-placeholder");
    }

    @Test
    @DisplayName("Admin 配置合并公共安全属性, spring.kafka.admin.properties.* 覆盖同名键")
    void shouldMergeCommonAndAdminProperties() {
        KafkaConnectionProperties connection = new KafkaConnectionProperties();
        connection.setBootstrapServers("broker:9092");
        connection.getProperties().put("security.protocol", "SASL_SSL");
        connection.getProperties().put("sasl.mechanism", "PLAIN");
        connection.getAdmin().getProperties().put("security.protocol", "SSL");
        connection.getAdmin().getProperties().put("request.timeout.ms", "4000");

        Map<String, Object> config = BatchKafkaClientSupport.adminConfig(connection);

        assertThat(config)
                .containsEntry("bootstrap.servers", "broker:9092")
                .containsEntry("sasl.mechanism", "PLAIN")
                .containsEntry("security.protocol", "SSL")
                .containsEntry("request.timeout.ms", "4000");
    }

    @Test
    @DisplayName("String consumer 基础配置写入集群地址、反序列化器与公共安全属性")
    void shouldBuildStringConsumerConfigWithCommonProperties() {
        KafkaConnectionProperties connection = new KafkaConnectionProperties();
        connection.setBootstrapServers("broker:9092");
        connection.getProperties().put("security.protocol", "SASL_SSL");

        Map<String, Object> config = BatchKafkaClientSupport.stringConsumerConfig(connection);

        assertThat(config)
                .containsEntry("bootstrap.servers", "broker:9092")
                .containsEntry("security.protocol", "SASL_SSL")
                .containsEntry("key.deserializer", "org.apache.kafka.common.serialization.StringDeserializer")
                .containsEntry("value.deserializer", "org.apache.kafka.common.serialization.StringDeserializer");
    }
}
