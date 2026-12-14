package io.github.pinpols.batch.common.startup;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.ApplicationNameProvider;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 应用就绪后输出一行构建身份，让本地与容器日志可直接回答“这次启动跑的是哪个版本”。
 *
 * <p>只读取运行包自身的 MANIFEST，不访问网络或配置中心；版本缺失时输出 {@code unknown}，避免把旧包或本地 IDE
 * 启动误标为某个提交。
 */
@Slf4j
public final class BuildIdentityLogger implements ApplicationListener<ApplicationReadyEvent> {

    private final String applicationName;

    public BuildIdentityLogger(Environment environment) {
        this.applicationName = ApplicationNameProvider.resolve(environment, BuildIdentity.UNKNOWN);
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        BuildIdentity identity = BuildIdentity.current(applicationName);
        log.info(
                "build identity {} pid={} host={}",
                identity.describe(),
                ProcessHandle.current().pid(),
                hostName());
    }

    static String hostName() {
        String host = System.getenv("HOSTNAME");
        if (EmptyValues.isBlank(host)) {
            host = System.getenv("COMPUTERNAME");
        }
        return EmptyValues.isBlank(host) ? BuildIdentity.UNKNOWN : host;
    }
}
