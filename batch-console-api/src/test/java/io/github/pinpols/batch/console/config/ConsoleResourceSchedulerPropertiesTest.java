package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("Console 平台共享 Worker 池部署配置")
class ConsoleResourceSchedulerPropertiesTest {

    @Test
    @DisplayName("通用配置绑定部署传入的共享池租户，缺省时保持关闭")
    void shouldBindSharedWorkerTenantOutsideLocalProfile() throws IOException {
        MockEnvironment environment = new MockEnvironment();
        ClassPathResource application = new ClassPathResource("application.yml");
        for (var source : new YamlPropertySourceLoader().load("application", application)) {
            environment.getPropertySources().addLast(source);
        }

        assertThat(bind(environment).getSharedTenantFallback()).isEmpty();

        environment.setProperty("BATCH_RESOURCE_SCHEDULER_SHARED_TENANT_FALLBACK", "platform-workers");

        assertThat(bind(environment).getSharedTenantFallback()).isEqualTo("platform-workers");
    }

    private ConsoleResourceSchedulerProperties bind(MockEnvironment environment) {
        return Binder.get(environment)
                .bind("batch.resource-scheduler", ConsoleResourceSchedulerProperties.class)
                .orElseGet(ConsoleResourceSchedulerProperties::new);
    }
}
