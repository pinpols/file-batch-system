package io.github.pinpols.batch.console.support.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.testing.BeanValidationContractVerifier;

@DisplayName("Console Bean Validation 死约束守卫: 带校验注解的 DTO 与配置类必须配 @Valid/@Validated")
class ConsoleBeanValidationContractTest {

    @Test
    @DisplayName("Console 控制器入参与 @ConfigurationProperties 不得存在未激活的校验注解")
    void shouldHaveNoDeadValidationConstraintsInConsole() throws Exception {
        BeanValidationContractVerifier.assertNoDeadConstraints(
                "io.github.pinpols.batch.console", ConsoleBeanValidationContractTest.class.getClassLoader());
    }
}
