package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.health.ObjectStoreStartupCheck;
import io.github.pinpols.batch.common.storage.BatchObjectStore;

@DisplayName("对象存储装配:启动自检沿用 bucket 与预签名可达性配置")
class BatchObjectStoreAutoConfigurationTest {

    @Test
    @DisplayName("装配启动自检时传递 verify-presign-reachable")
    void shouldWireStartupCheckWithPresignFlag() {
        @SuppressWarnings("unchecked")
        ObjectProvider<KafkaNamespaceProperties> namespaceProvider = mock(ObjectProvider.class);
        BatchObjectStoreAutoConfiguration configuration = new BatchObjectStoreAutoConfiguration(namespaceProvider);
        S3StorageProperties properties = new S3StorageProperties();
        properties.setBucket("bucket");
        properties.setVerifyPresignReachable(true);

        assertThat(configuration.objectStoreStartupCheck(mock(BatchObjectStore.class), properties))
                .isInstanceOf(ObjectStoreStartupCheck.class);
    }
}
