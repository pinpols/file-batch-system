package io.github.pinpols.batch.common.startup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationListener;
import org.springframework.mock.env.MockEnvironment;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@DisplayName("构建身份:运行包版本与来源")
class BuildIdentityTest {

    @Test
    @DisplayName("MANIFEST 同时提供版本与源码版本")
    void shouldReadVersionAndCommit_whenManifestCarriesBuildMetadata() {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Implementation-Version", "1.2.3");
        manifest.getMainAttributes().putValue("Implementation-Build-SHA", "abc123");

        BuildIdentity identity = BuildIdentity.fromManifest(manifest, "batch-orchestrator");

        assertThat(identity.describe()).isEqualTo("app=batch-orchestrator version=1.2.3 commit=abc123");
    }

    @Test
    @DisplayName("缺少构建来源时明确标注 unknown，不伪造版本")
    void shouldReportUnknown_whenBuildMetadataIsMissing() {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");

        BuildIdentity identity = BuildIdentity.fromManifest(manifest, "batch-console-api");

        assertThat(identity.version()).isEqualTo("unknown");
        assertThat(identity.commit()).isEqualTo("unknown");
        assertThat(identity.app()).isEqualTo("batch-console-api");
    }

    @Test
    @DisplayName("从 target/classes 等非 jar 路径启动时仍返回可用身份")
    void shouldKeepApplicationName_whenRunningOutsidePackagedJar() {
        BuildIdentity identity = BuildIdentity.current("batch-worker-import");

        assertThat(identity.app()).isEqualTo("batch-worker-import");
        assertThat(identity.describe()).contains("version=").contains("commit=");
    }

    @Test
    @DisplayName("Spring Boot 嵌套类路径解析到外层运行包")
    void shouldResolveOuterJar_whenClassLoadedFromSpringBootNestedPath() throws Exception {
        Path path = BuildIdentity.jarPathOf(URI.create("jar:file:/opt/apps/batch-trigger.jar!/BOOT-INF/classes!/")
                .toURL());

        assertThat(path).isEqualTo(Path.of("/opt/apps/batch-trigger.jar"));
    }

    @Test
    @DisplayName("从 Boot 内嵌依赖中定位带空格的外层应用包")
    void shouldResolveApplicationJar_whenLoadedFromNestedDependency() {
        Path path = BuildIdentity.jarPathOf("jar:nested:/opt/my%20app/trigger.jar/!BOOT-INF/lib/common.jar!/");
        assertThat(path).isEqualTo(Path.of("/opt/my app/trigger.jar"));
    }

    @Test
    @DisplayName("非文件协议不尝试读取 MANIFEST")
    void shouldReturnNull_whenLocationIsNotFileProtocol() throws Exception {
        assertThat(BuildIdentity.jarPathOf(
                        URI.create("https://example.com/app.jar").toURL()))
                .isNull();
    }

    @Test
    @DisplayName("自动配置注册监听器，且已有同名单例时不重复注册")
    void shouldRegisterListenerOnlyWhenAbsent() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BatchBuildIdentityAutoConfiguration.class))
                .run(context -> assertThat(context).hasBean("buildIdentityLogger"));

        ApplicationListener<ApplicationReadyEvent> existing = event -> {};
        new ApplicationContextRunner()
                .withBean("buildIdentityLogger", ApplicationListener.class, () -> existing)
                .withConfiguration(AutoConfigurations.of(BatchBuildIdentityAutoConfiguration.class))
                .run(context ->
                        assertThat(context.getBean("buildIdentityLogger")).isSameAs(existing));
    }

    @Test
    @DisplayName("应用就绪后输出含应用名、版本、来源、进程与主机的构建身份日志")
    void shouldLogBuildIdentity_whenApplicationIsReady() {
        Logger logger = (Logger) LoggerFactory.getLogger(BuildIdentityLogger.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            MockEnvironment environment = new MockEnvironment();
            environment.setProperty("spring.application.name", "batch-orchestrator");
            BuildIdentityLogger listener = new BuildIdentityLogger(environment);

            listener.onApplicationEvent(mock(ApplicationReadyEvent.class));

            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getFormattedMessage())
                    .matches("build identity app=batch-orchestrator version=\\S+ commit=\\S+ pid=\\d+ host=\\S+");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
