package io.github.pinpols.batch.common.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;
import lombok.ToString;

/**
 * Kafka broker 连接配置。
 *
 * <p>{@link #properties} 绑定 {@code spring.kafka.properties.*}，用于存放所有 Kafka 客户端共享的原生配置，例如
 * {@code security.protocol}、{@code sasl.mechanism}、{@code sasl.jaas.config}、{@code ssl.*}。该 Map 可能包含
 * SASL JAAS 凭据（credential），不要把内容直接打印到日志或暴露到运行时配置接口。
 *
 * <p>{@link Admin} 绑定 {@code spring.kafka.admin.*}，只对 {@code KafkaAdmin} / {@code AdminClient} 生效，优先级高于
 * {@link #properties} 中的同名键。
 */
@Data
@ConfigurationProperties(prefix = "spring.kafka")
public class KafkaConnectionProperties {

    /** Kafka 集群地址（逗号分隔）。 */
    private String bootstrapServers;

    /** 原生配置可能包含 sasl.jaas.config、ssl.key.password 等凭据，仅经密钥系统注入。 */
    @ToString.Exclude
    private Map<String, String> properties = new LinkedHashMap<>();

    /** KafkaAdmin 专属配置。 */
    private final Admin admin = new Admin();

    @Data
    public static class Admin {

        /** KafkaAdmin 原生配置，覆盖 {@code spring.kafka.properties.*} 中的同名键。 */
        @ToString.Exclude
        private Map<String, String> properties = new LinkedHashMap<>();
    }
}
