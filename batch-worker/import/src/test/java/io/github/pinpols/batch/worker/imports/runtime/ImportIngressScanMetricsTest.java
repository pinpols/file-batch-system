package io.github.pinpols.batch.worker.imports.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.worker.imports.config.ImportScannerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("导入入口扫描指标: 扫描结果分类与登记失败分支")
class ImportIngressScanMetricsTest {

    @Test
    @DisplayName("租约不可用、租约丢失与未写入/异常分支准确计入对应计数器")
    void shouldRecordLeaseAndRegistrationFailureOutcomes() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ImportScannerProperties properties = new ImportScannerProperties();
        properties.setEnabled(true);
        ImportIngressScanMetrics metrics = new ImportIngressScanMetrics(registry, properties);

        metrics.scanCompleted(ImportIngressScanner.ScanResult.LEASE_UNAVAILABLE);
        metrics.scanCompleted(ImportIngressScanner.ScanResult.LEASE_LOST);
        metrics.scanCompleted(ImportIngressScanner.ScanResult.DISABLED);

        assertThat(registry.get("batch.import.ingress.scan")
                        .tag("outcome", "lease_unavailable")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("batch.import.ingress.scan")
                        .tag("outcome", "lease_lost")
                        .counter()
                        .count())
                .isEqualTo(1.0);

        assertThat(metrics.register(Instant.now(), "registered", () -> false)).isFalse();
        assertThat(registry.find("batch.import.ingress.registration")
                        .tag("outcome", "registered")
                        .counter())
                .isNull();

        assertThatThrownBy(() -> metrics.register(Instant.now(), "registered", () -> {
                    throw new IllegalStateException("db error");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(registry.get("batch.import.ingress.registration")
                        .tag("outcome", "failure")
                        .counter()
                        .count())
                .isEqualTo(1.0);
    }
}
