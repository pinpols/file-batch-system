package io.github.pinpols.batch.common.config;

import java.util.HashMap;
import java.util.Map;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 统一的 Kafka 客户端连接配置构建器。
 *
 * <p>把 {@code spring.kafka.bootstrap-servers} 与 {@code spring.kafka.properties.*}（安全协议 / SASL / SSL）
 * 合并为 AdminClient 和 String consumer 的基础配置，避免各模块只带 bootstrap、遗漏安全参数。调用方可在返回的可变 Map
 * 上继续覆盖模块专属配置。
 *
 * <p>Spring Kafka 是可选依赖。保留原生配置键与类名字符串，使不含 Kafka 客户端的模块仍可使用公共配置模型。
 */
public final class BatchKafkaClientSupport {

    private static final String BOOTSTRAP_SERVERS = "bootstrap.servers";
    private static final String KEY_DESERIALIZER = "key.deserializer";
    private static final String VALUE_DESERIALIZER = "value.deserializer";
    private static final String STRING_DESERIALIZER = "org.apache.kafka.common.serialization.StringDeserializer";

    private BatchKafkaClientSupport() {}

    /** 构建 KafkaAdmin / AdminClient 配置；{@code spring.kafka.admin.properties.*} 覆盖公共属性。 */
    public static Map<String, Object> adminConfig(KafkaConnectionProperties connection) {
        Map<String, Object> config = new HashMap<>();
        config.put(BOOTSTRAP_SERVERS, connection.getBootstrapServers());
        putAll(config, connection.getProperties());
        putAll(config, connection.getAdmin().getProperties());
        return config;
    }

    /** 构建 String consumer 基础配置，包含可选的公共安全属性。 */
    public static Map<String, Object> stringConsumerConfig(KafkaConnectionProperties connection) {
        return stringConsumerConfig(connection.getBootstrapServers(), connection.getProperties());
    }

    /** 构建 String consumer 基础配置，适用于 bootstrap 与公共属性来自不同配置源的模块。 */
    public static Map<String, Object> stringConsumerConfig(
            String bootstrapServers, Map<String, String> commonProperties) {
        Map<String, Object> config = new HashMap<>();
        config.put(BOOTSTRAP_SERVERS, bootstrapServers);
        putAll(config, commonProperties);
        config.put(KEY_DESERIALIZER, STRING_DESERIALIZER);
        config.put(VALUE_DESERIALIZER, STRING_DESERIALIZER);
        return config;
    }

    private static void putAll(Map<String, Object> target, Map<String, String> source) {
        if (EmptyValues.isNotEmpty(source)) {
            target.putAll(source);
        }
    }
}
