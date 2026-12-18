package io.github.pinpols.batch.common.config;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.pinpols.batch.common.health.BatchStartupSelfCheck;
import io.github.pinpols.batch.common.health.BatchStartupSelfCheckProperties;
import io.github.pinpols.batch.common.health.FlywayStartupChecker;
import io.github.pinpols.batch.common.health.StartupFlywayChecker;
import io.github.pinpols.batch.common.mapper.InformationSchemaMapper;
import io.micrometer.core.instrument.MeterRegistry;

@AutoConfiguration
@ConditionalOnProperty(
        prefix = "batch.startup-self-check",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@EnableConfigurationProperties(BatchStartupSelfCheckProperties.class)
/** 按开关装配启动期基础设施与迁移自检。 */
public class BatchStartupSelfCheckAutoConfiguration {

    @Bean
    public BatchStartupSelfCheck batchStartupSelfCheck(
            InformationSchemaMapper informationSchemaMapper,
            BatchStartupSelfCheckProperties properties,
            ObjectProvider<StartupFlywayChecker> flywayCheckerProvider,
            ConfigurableApplicationContext applicationContext,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        return new BatchStartupSelfCheck(
                informationSchemaMapper, properties, flywayCheckerProvider, applicationContext, meterRegistryProvider);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.flywaydb.core.Flyway")
    static class FlywayStartupCheckConfiguration {

        @Bean
        StartupFlywayChecker startupFlywayChecker(ObjectProvider<Flyway> flywayProvider) {
            return new FlywayStartupChecker(flywayProvider);
        }
    }
}
