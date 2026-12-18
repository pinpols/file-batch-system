package io.github.pinpols.batch.common.health;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;

/** 基于可选依赖 {@code flyway-core} 的启动期迁移校验实现。 */
public class FlywayStartupChecker implements StartupFlywayChecker {

    private final ObjectProvider<Flyway> flywayProvider;

    public FlywayStartupChecker(ObjectProvider<Flyway> flywayProvider) {
        this.flywayProvider = flywayProvider;
    }

    @Override
    public void verify(BatchStartupSelfCheckProperties properties, List<String> problems) {
        Flyway flyway = flywayProvider.getIfAvailable();
        runFlywayValidate(properties, flyway, problems);
        runRequiredFlywayVersions(properties, flyway, problems);
    }

    private void runFlywayValidate(BatchStartupSelfCheckProperties properties, Flyway flyway, List<String> problems) {
        if (!properties.isFlywayValidate()) {
            return;
        }
        if (flyway == null) {
            problems.add("已开启 flyway-validate，但当前上下文不存在 Flyway bean，无法执行校验。");
            return;
        }
        try {
            flyway.validate();
        } catch (Exception ex) {
            SwallowedExceptionLogger.warn(FlywayStartupChecker.class, "catch:Exception", ex);
            problems.add("Flyway 脚本校验失败：" + ex.getMessage());
        }
    }

    private void runRequiredFlywayVersions(
            BatchStartupSelfCheckProperties properties, Flyway flyway, List<String> problems) {
        if (EmptyValues.isEmpty(properties.getRequiredFlywayVersions())) {
            return;
        }
        if (flyway == null) {
            problems.add("配置了 required-flyway-versions，但当前上下文不存在 Flyway bean，无法读取已应用迁移。");
            return;
        }
        try {
            Set<String> applied =
                    Arrays.stream(appliedFlywayVersionsFrom(flyway)).collect(Collectors.toSet());
            for (String version : properties.getRequiredFlywayVersions()) {
                if (!applied.contains(version)) {
                    problems.add("缺少迁移版本：V" + version + "（请确认对应脚本已应用）。");
                }
            }
        } catch (Exception ex) {
            SwallowedExceptionLogger.warn(FlywayStartupChecker.class, "catch:Exception", ex);
            problems.add("读取 Flyway 已应用迁移信息失败：" + ex.getMessage());
        }
    }

    private static String[] appliedFlywayVersionsFrom(Flyway flyway) {
        MigrationInfo[] applied = flyway.info().applied();
        String[] versions = new String[applied.length];
        for (int i = 0; i < applied.length; i++) {
            MigrationVersion version = applied[i].getVersion();
            versions[i] = version == null ? "" : version.getVersion();
        }
        return versions;
    }
}
