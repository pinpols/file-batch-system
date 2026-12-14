package io.github.pinpols.batch.common.startup;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * 为所有应用注册构建身份日志。
 *
 * <p>按 bean 名判断是否已存在，避免把其它 {@link ApplicationListener} 当成同一 bean 而跳过注册。
 */
@AutoConfiguration
public class BatchBuildIdentityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "buildIdentityLogger")
    public ApplicationListener<ApplicationReadyEvent> buildIdentityLogger(Environment environment) {
        return new BuildIdentityLogger(environment);
    }
}
