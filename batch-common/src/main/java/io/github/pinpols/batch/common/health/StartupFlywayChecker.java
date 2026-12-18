package io.github.pinpols.batch.common.health;

import java.util.List;

/**
 * 启动自检的 Flyway 迁移校验扩展点。
 *
 * <p>与 {@link BatchStartupSelfCheck} 解耦，避免未引入可选依赖 {@code flyway-core} 的应用
 * 在解析启动自检 Bean 签名时触发 {@code org.flywaydb.core.Flyway} 类加载。
 */
public interface StartupFlywayChecker {

    void verify(BatchStartupSelfCheckProperties properties, List<String> problems);
}
