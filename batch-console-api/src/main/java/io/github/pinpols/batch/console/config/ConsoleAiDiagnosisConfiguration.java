package io.github.pinpols.batch.console.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.pinpols.batch.console.domain.audit.diagnosis.port.DiagnosisRankingPort;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis.DisabledDiagnosisRankingAdapter;

/**
 * Console AI 诊断 Harness 默认装配骨架。
 *
 * <p>默认仅装配无状态纯 Java 投影构造器、校验器与 fail-closed 的 {@link DisabledDiagnosisRankingAdapter}，不引入任何外部模型客户端依赖；后续
 * H01–H03 批次按需挂载授权、取数、规则与受控推理适配器。
 */
@Configuration(proxyBeanMethods = false)
public class ConsoleAiDiagnosisConfiguration {

    @Bean
    public DiagnosisProjectionBuilder diagnosisProjectionBuilder() {
        return new DiagnosisProjectionBuilder();
    }

    @Bean
    public DiagnosisRankingValidator diagnosisRankingValidator() {
        return new DiagnosisRankingValidator();
    }

    @Bean
    @ConditionalOnMissingBean(DiagnosisRankingPort.class)
    public DiagnosisRankingPort diagnosisRankingPort() {
        return new DisabledDiagnosisRankingAdapter();
    }
}
