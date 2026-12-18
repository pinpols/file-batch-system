package io.github.pinpols.batch.common.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("Flyway 启动自检校验器：脚本校验、必需版本核验与异常降级记录")
class FlywayStartupCheckerTest {

    @Test
    @DisplayName("未开启 validate 且未配置必需版本时直接跳过，不记录问题")
    void shouldSkipChecks_whenNoFlywayRulesConfigured() {
        ObjectProvider<Flyway> provider = providerOf(null);
        FlywayStartupChecker checker = new FlywayStartupChecker(provider);
        BatchStartupSelfCheckProperties properties = new BatchStartupSelfCheckProperties();
        List<String> problems = new ArrayList<>();

        checker.verify(properties, problems);

        assertThat(problems).isEmpty();
    }

    @Test
    @DisplayName("上下文缺少 Flyway Bean 时分别记录 validate 与必需版本缺失提示")
    void shouldRecordProblems_whenFlywayBeanAbsent() {
        FlywayStartupChecker checker = new FlywayStartupChecker(providerOf(null));
        BatchStartupSelfCheckProperties properties = new BatchStartupSelfCheckProperties();
        properties.setFlywayValidate(true);
        properties.setRequiredFlywayVersions(List.of("1"));
        List<String> problems = new ArrayList<>();

        checker.verify(properties, problems);

        assertThat(problems).hasSize(2);
        assertThat(problems.get(0)).contains("flyway-validate");
        assertThat(problems.get(1)).contains("required-flyway-versions");
    }

    @Test
    @DisplayName("Flyway 存在时执行 validate 并核验已应用版本（兼容无版本号的可重复迁移）")
    void shouldValidateAndDetectMissingRequiredVersions_whenFlywayPresent() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        MigrationInfo appliedV1 = mock(MigrationInfo.class);
        MigrationInfo repeatable = mock(MigrationInfo.class);
        when(appliedV1.getVersion()).thenReturn(MigrationVersion.fromVersion("1"));
        when(repeatable.getVersion()).thenReturn(null);
        when(infoService.applied()).thenReturn(new MigrationInfo[] {appliedV1, repeatable});
        when(flyway.info()).thenReturn(infoService);

        FlywayStartupChecker checker = new FlywayStartupChecker(providerOf(flyway));
        BatchStartupSelfCheckProperties properties = new BatchStartupSelfCheckProperties();
        properties.setFlywayValidate(true);
        properties.setRequiredFlywayVersions(List.of("1", "2"));
        List<String> problems = new ArrayList<>();

        checker.verify(properties, problems);

        verify(flyway).validate();
        assertThat(problems).singleElement().asString().contains("V2");
    }

    @Test
    @DisplayName("Flyway validate 或读取已应用迁移抛异常时记录可读问题而不中断启动自检")
    void shouldRecordProblems_whenFlywayOperationsThrow() {
        Flyway flyway = mock(Flyway.class);
        doThrow(new IllegalStateException("checksum mismatch")).when(flyway).validate();
        when(flyway.info()).thenThrow(new IllegalStateException("history table unreadable"));

        FlywayStartupChecker checker = new FlywayStartupChecker(providerOf(flyway));
        BatchStartupSelfCheckProperties properties = new BatchStartupSelfCheckProperties();
        properties.setFlywayValidate(true);
        properties.setRequiredFlywayVersions(List.of("1"));
        List<String> problems = new ArrayList<>();

        checker.verify(properties, problems);

        assertThat(problems).hasSize(2);
        assertThat(problems.get(0)).contains("checksum mismatch");
        assertThat(problems.get(1)).contains("history table unreadable");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<Flyway> providerOf(Flyway flyway) {
        ObjectProvider<Flyway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(flyway);
        return provider;
    }
}
