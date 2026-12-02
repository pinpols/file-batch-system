package io.github.pinpols.batch.worker.dispatchs.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.worker.dispatchs.mapper.FileDispatchMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("文件分发回执指标")
class FileDispatchReceiptMetricsTest {
    @Test
    @DisplayName("只有首次更新至 ACKED 的记录计入成功回执")
    void shouldCountReceiptOnlyOnce_whenAckIsRetried() {
        var mapper = mock(FileDispatchMapper.class);
        when(mapper.markAcked(any())).thenReturn(1, 0);
        var registry = new SimpleMeterRegistry();
        var repository = new FileDispatchRepository(mapper, registry);
        var counter = registry.get("dispatch.receipt.total")
                .tag("workerType", "DISPATCH")
                .counter();
        assertThat(counter.count()).isZero();

        assertThat(repository.markAcked("tenant", 1L, "channel", "receipt")).isEqualTo(1);
        assertThat(repository.markAcked("tenant", 1L, "channel", "receipt")).isZero();
        assertThat(counter.count()).isEqualTo(1.0);
    }
}
