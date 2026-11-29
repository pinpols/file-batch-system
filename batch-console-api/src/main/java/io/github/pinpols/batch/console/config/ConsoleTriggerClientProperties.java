package io.github.pinpols.batch.console.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import lombok.Data;

import jakarta.validation.constraints.Min;

@Data
@Validated
@ConfigurationProperties(prefix = "batch.console.trigger")
/** Console 调用 Trigger 内部接口的连接参数。 */
public class ConsoleTriggerClientProperties {

    private String baseUrl = "";

    @Min(1)
    private long connectTimeoutMillis = 5000L;

    @Min(1)
    private long readTimeoutMillis = 30000L;
}
