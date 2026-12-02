package io.github.pinpols.batch.worker.imports.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.worker.imports.config.ImportScannerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/** 入口扫描及登记指标仅使用固定结果标签，覆盖定时和事件触发的同一条链路。 */
@Component
class ImportIngressScanMetrics {
    private static final String OUTCOME = "outcome";
    private static final String SCAN = "batch.import.ingress.scan";
    private static final String REGISTRATION = "batch.import.ingress.registration";

    private final MeterRegistry registry;
    private final AtomicLong lastSuccess = new AtomicLong();
    private final Counter scanSucceeded;
    private final Counter scanFailed;
    private final Counter leaseUnavailable;
    private final Counter ownershipInactive;
    private final Counter leaseLost;
    private final Counter registrationFailed;
    private final Timer registrationDelay;

    ImportIngressScanMetrics(MeterRegistry registry, ImportScannerProperties properties) {
        this.registry = registry;
        scanSucceeded = registry.counter(SCAN, OUTCOME, "success");
        scanFailed = registry.counter(SCAN, OUTCOME, "failure");
        leaseUnavailable = registry.counter(SCAN, OUTCOME, "lease_unavailable");
        leaseLost = registry.counter(SCAN, OUTCOME, "lease_lost");
        ownershipInactive = registry.counter(SCAN, OUTCOME, "ownership_inactive");
        registrationFailed = registry.counter(REGISTRATION, OUTCOME, "failure");
        registrationDelay = registry.timer(REGISTRATION + ".delay");
        Gauge.builder(SCAN + ".enabled", properties, config -> config.isEnabled() ? 1 : 0)
                .register(registry);
        Gauge.builder(SCAN + ".last.success.timestamp.seconds", lastSuccess, AtomicLong::get)
                .register(registry);
    }

    void scanCompleted(ImportIngressScanner.ScanResult result) {
        switch (result) {
            case STARTED -> {
                scanSucceeded.increment();
                lastSuccess.accumulateAndGet(BatchDateTimeSupport.utcNow().getEpochSecond(), Math::max);
            }
            case LEASE_UNAVAILABLE -> leaseUnavailable.increment();
            case LEASE_LOST -> leaseLost.increment();
            case OWNERSHIP_INACTIVE -> ownershipInactive.increment();
            case DISABLED -> {}
        }
    }

    void scanFailed() {
        scanFailed.increment();
    }

    /** 成功只在提交后计数，数据库围栏的回滚也归入登记失败。 */
    boolean register(Instant lastModified, String outcome, BooleanSupplier write) {
        boolean written;
        try {
            written = write.getAsBoolean();
        } catch (RuntimeException ex) {
            registrationFailed.increment();
            throw ex;
        }
        if (!written) {
            return false;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            registrationCommitted(lastModified, outcome);
            return true;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    registrationCommitted(lastModified, outcome);
                } else {
                    registrationFailed.increment();
                }
            }
        });
        return true;
    }

    private void registrationCommitted(Instant lastModified, String outcome) {
        registry.counter(REGISTRATION, OUTCOME, outcome).increment();
        Instant now = BatchDateTimeSupport.utcNow();
        if (lastModified != null && !lastModified.isAfter(now)) {
            registrationDelay.record(Duration.between(lastModified, now));
        }
    }
}
