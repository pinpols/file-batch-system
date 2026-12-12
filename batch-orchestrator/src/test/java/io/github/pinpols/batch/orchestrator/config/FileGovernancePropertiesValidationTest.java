package io.github.pinpols.batch.orchestrator.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

import jakarta.validation.Validation;
import jakarta.validation.Validator;

@DisplayName("文件治理配置校验:预签名 TTL 不超过 SigV4 7 天上限")
class FileGovernancePropertiesValidationTest {

    private final Validator validator =
            Validation.buildDefaultValidatorFactory().getValidator();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(BindingConfiguration.class);

    @Test
    @DisplayName("超过 604800 秒时命中原生校验约束")
    void shouldRejectPresignExpiryAboveSigV4Limit() {
        FileGovernanceProperties properties = new FileGovernanceProperties();
        properties.getAccess().setPresignExpirySeconds(604_801);

        assertThat(validator.validate(properties))
                .anyMatch(violation -> violation.getPropertyPath().toString().endsWith("presignExpirySeconds"));
    }

    @Test
    @DisplayName("等于 604800 秒时通过校验")
    void shouldAcceptSevenDays() {
        FileGovernanceProperties properties = new FileGovernanceProperties();
        properties.getAccess().setPresignExpirySeconds(604_800);

        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    @DisplayName("Spring 配置绑定超过上限时启动失败")
    void shouldFailBindingWhenAboveLimit() {
        runner.withPropertyValues("batch.file-governance.access.presign-expiry-seconds=604801")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(FileGovernanceProperties.class)
    static class BindingConfiguration {}
}
