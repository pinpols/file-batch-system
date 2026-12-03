package io.github.pinpols.batch.worker.imports.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
    private static final String PENDING = "batch.import.ingress.pending";

    private final MeterRegistry registry;
    private final AtomicLong lastSuccess = new AtomicLong();
    private final AtomicLong pendingCount = new AtomicLong();
    private final AtomicReference<Instant> oldestPendingLastModified = new AtomicReference<>();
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
        Gauge.builder(PENDING + ".count", pendingCount, AtomicLong::get).register(registry);
        Gauge.builder(
                        PENDING + ".oldest.age.seconds",
                        oldestPendingLastModified,
                        ImportIngressScanMetrics::pendingAgeSeconds)
                .register(registry);
    }

    /** 记录本轮有界 APPLY 扫完后的待登记积压数与最老等待对象的修改时间，零额外对象存储遍历。 */
    void recordPendingBacklog(long count, Instant oldestLastModified) {
        if (count <= 0L) {
            pendingCount.set(0L);
            oldestPendingLastModified.set(null);
            return;
        }
        pendingCount.set(count);
        oldestPendingLastModified.set(oldestLastModified);
    }

    private static double pendingAgeSeconds(AtomicReference<Instant> oldestRef) {
        Instant oldest = oldestRef.get();
        if (oldest == null) {
            return 0.0;
        }
        Instant now = BatchDateTimeSupport.utcNow();
        return oldest.isAfter(now) ? 0.0 : Duration.between(oldest, now).toSeconds();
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
