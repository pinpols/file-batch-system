package io.github.pinpols.batch.common.config;

import java.util.HashMap;
import java.util.Map;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 统一构建 String⇄String Kafka producer 配置,消除 orchestrator / worker-core / trigger 各自 hand-build 的 acks
 * / 幂等 / 超时 / 背压参数漂移。
 *
 * <p>来源:{@link BatchKafkaProducerProperties}(绑定 {@code spring.kafka.producer.*})+ 调用方传入的 {@code
 * bootstrap-servers}(仍走 {@code spring.kafka.bootstrap-servers},不入 properties 避免重复)。 返回可变
 * Map,调用方可在其上再 {@code put} 覆盖个别键(如 trigger 按 sendTimeout 推导的 {@code max.block.ms})。
 *
 * <p>Spring Kafka 是可选依赖。保留原生配置键与类名字符串，使不含 Kafka 客户端的模块仍可使用公共配置模型。
 */
public final class BatchKafkaProducerSupport {

    private static final String BOOTSTRAP_SERVERS = "bootstrap.servers";
    private static final String KEY_SERIALIZER = "key.serializer";
    private static final String VALUE_SERIALIZER = "value.serializer";
    private static final String ACKS = "acks";
    private static final String RETRIES = "retries";
    private static final String STRING_SERIALIZER = "org.apache.kafka.common.serialization.StringSerializer";

    private BatchKafkaProducerSupport() {}

    /**
     * 构建统一的 producer 配置 Map(bootstrap + String serializers + 全局 acks/retries/properties.*)。
     *
     * @param bootstrapServers {@code spring.kafka.bootstrap-servers}
     * @param props 绑定 {@code spring.kafka.producer.*} 的统一配置
     * @return 可变配置 Map(可被调用方覆盖个别键)
     */
    public static Map<String, Object> stringProducerConfig(
            String bootstrapServers, BatchKafkaProducerProperties props) {
        return stringProducerConfig(bootstrapServers, Map.of(), props);
    }

    /**
     * 构建统一的 producer 配置 Map，并合并 {@code spring.kafka.properties.*} 中的公共连接参数（安全协议 / SASL /
     * SSL）。
     *
     * @param connection {@code spring.kafka.*} 公共连接配置
     * @param props 绑定 {@code spring.kafka.producer.*} 的统一配置
     * @return 可变配置 Map(可被调用方覆盖个别键)
     */
    public static Map<String, Object> stringProducerConfig(
            KafkaConnectionProperties connection, BatchKafkaProducerProperties props) {
        return stringProducerConfig(connection.getBootstrapServers(), connection.getProperties(), props);
    }

    /**
     * 构建统一的生产者配置 Map，适用于 bootstrap 与公共属性来自不同配置源的模块。
     *
     * @param bootstrapServers 集群地址
     * @param commonProperties {@code spring.kafka.properties.*} 公共连接参数
     * @param props 绑定 {@code spring.kafka.producer.*} 的统一配置
     * @return 可变配置 Map(可被调用方覆盖个别键)
     */
    public static Map<String, Object> stringProducerConfig(
            String bootstrapServers, Map<String, ?> commonProperties, BatchKafkaProducerProperties props) {
        Map<String, Object> cfg = new HashMap<>();
        cfg.put(BOOTSTRAP_SERVERS, bootstrapServers);
        // 公共连接参数先落,下面的专用键与 producer properties.* 可覆盖同名项
        if (EmptyValues.isNotEmpty(commonProperties)) {
            cfg.putAll(commonProperties);
        }
        cfg.put(KEY_SERIALIZER, STRING_SERIALIZER);
        cfg.put(VALUE_SERIALIZER, STRING_SERIALIZER);
        if (props.getAcks() != null && !props.getAcks().isBlank()) {
            cfg.put(ACKS, props.getAcks());
        }
        cfg.put(RETRIES, props.getRetries());
        // properties.* 原样透传:键即 Kafka client 配置名,值为 String(client 自行解析)
        if (props.getProperties() != null) {
            cfg.putAll(props.getProperties());
        }
        return cfg;
    }
}
