package io.github.pinpols.batch.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.testing.BeanValidationContractVerifier;

@DisplayName("batch-common Bean Validation 死约束守卫: 带校验注解的配置类必须标注 @Validated")
class CommonBeanValidationContractTest {

    @Test
    @DisplayName("batch-common 下所有 @ConfigurationProperties 不得存在未激活的校验注解")
    void shouldHaveNoDeadValidationConstraintsInCommon() throws Exception {
        BeanValidationContractVerifier.assertNoDeadConstraints(
                "io.github.pinpols.batch.common", CommonBeanValidationContractTest.class.getClassLoader());
    }
}
