package io.github.pinpols.batch.testing;

import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import com.github.dockerjava.api.command.InspectContainerResponse;

/** Kafka 测试容器统一工厂，集中维护测试镜像。 */
public final class TestKafkaContainers {

    private TestKafkaContainers() {}

    // 资源生命周期由调用方管理：容器分别由 Testcontainers 扩展或共享集成测试基类关闭。
    @SuppressWarnings("resource")
    public static KafkaContainer create() {
        KafkaContainer container = new ReadyKafkaContainer()
                .withEnv("LANG", TestContainerImages.UTF8_LOCALE)
                .withEnv("LC_ALL", TestContainerImages.UTF8_LOCALE);
        TestContainerLabels.markOwned(container);
        return container;
    }

    // Testcontainers 2.0.5 默认只等待脚本出现。Docker 仍持有写句柄时执行会触发 ETXTBSY。
    // 等父类完成复制后再发出启动信号，保留原有 broker 就绪检查和超时。
    private static final class ReadyKafkaContainer extends KafkaContainer {
        private static final String READY = "/tmp/batch-kafka-starter.ready";

        private ReadyKafkaContainer() {
            super(DockerImageName.parse(TestContainerImages.KAFKA));
            withCommand(
                    "/bin/bash",
                    "-c",
                    "until [ -f " + READY + " ]; do sleep 0.1; done; exec /tmp/testcontainers_start.sh");
        }

        @Override
        protected void containerIsStarting(InspectContainerResponse containerInfo) {
            super.containerIsStarting(containerInfo);
            copyFileToContainer(Transferable.of("ready"), READY);
        }
    }
}
