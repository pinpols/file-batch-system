package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;

/**
 * 服务端诊断快照执行事实登记表（R5）。
 *
 * <p>在服务端产出诊断快照时按 {@code tenantId + snapshotRef} 登记权威的 {@code modelInvoked} 与 {@code degraded}
 * 标志；用户提交反馈时由服务端按快照引用关联真实执行事实，防止客户端伪造执行标志污染治理聚合统计。
 */
public final class ConsoleAiDiagnosisSnapshotRegistry {

    public static final ConsoleAiDiagnosisSnapshotRegistry NOOP =
            new ConsoleAiDiagnosisSnapshotRegistry(Clock.systemUTC(), Duration.ofHours(24), 0);

    private static final Duration DEFAULT_RETENTION = Duration.ofHours(24);
    private static final int DEFAULT_MAX_ENTRIES = 20_000;
    private static final int CLEANUP_INTERVAL_OPS = 256;

    private final Clock clock;
    private final Duration retention;
    private final int maxEntries;
    private final SharedStore sharedStore;
    private final ConcurrentHashMap<String, ExecutionFact> entries = new ConcurrentHashMap<>();
    private final AtomicInteger opsSinceCleanup = new AtomicInteger(0);

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock) {
        this(clock, DEFAULT_RETENTION, DEFAULT_MAX_ENTRIES, null);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock, SharedStore sharedStore) {
        this(clock, DEFAULT_RETENTION, DEFAULT_MAX_ENTRIES, sharedStore);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock, Duration retention, int maxEntries) {
        this(clock, retention, maxEntries, null);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(
            Clock clock, Duration retention, int maxEntries, SharedStore sharedStore) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.retention =
                retention == null || retention.isNegative() || retention.isZero() ? DEFAULT_RETENTION : retention;
        this.maxEntries = Math.max(0, maxEntries);
        this.sharedStore = sharedStore;
    }

    public boolean isEnabled() {
        return maxEntries > 0;
    }

    public void recordOutcome(String tenantId, DiagnosisOutcome outcome) {
        if (maxEntries == 0
                || EmptyValues.isBlank(tenantId)
                || outcome == null
                || outcome.snapshot() == null
                || EmptyValues.isBlank(outcome.snapshot().snapshotRef())) {
            return;
        }
        Instant now = Instant.now(clock);
        maybeCleanup(now);
        String key = entryKey(tenantId, outcome.snapshot().snapshotRef());
        ExecutionFact fact = new ExecutionFact(outcome.modelInvoked(), outcome.degraded(), now.plus(retention));
        if (sharedStore != null) {
            sharedStore.save(key, fact, retention);
        }
        putLocal(key, fact, now);
    }

    public Optional<ExecutionFact> find(String tenantId, String snapshotRef) {
        if (maxEntries == 0 || EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(snapshotRef)) {
            return Optional.empty();
        }
        String key = entryKey(tenantId, snapshotRef);
        Instant now = Instant.now(clock);
        ExecutionFact fact = entries.get(key);
        if (fact != null) {
            if (now.isAfter(fact.expiresAt())) {
                entries.remove(key, fact);
            } else {
                return Optional.of(fact);
            }
        }
        if (sharedStore != null) {
            Optional<ExecutionFact> shared = sharedStore.find(key);
            if (shared.isPresent()) {
                ExecutionFact remoteFact = shared.get();
                if (!now.isAfter(remoteFact.expiresAt())) {
                    putLocal(key, remoteFact, now);
                    return Optional.of(remoteFact);
                }
            }
        }
        return Optional.empty();
    }

    private void putLocal(String key, ExecutionFact fact, Instant now) {
        if (entries.size() >= maxEntries && !entries.containsKey(key)) {
            evictExpired(now);
            if (entries.size() >= maxEntries) {
                return;
            }
        }
        entries.put(key, fact);
    }

    private void maybeCleanup(Instant now) {
        if (opsSinceCleanup.incrementAndGet() >= CLEANUP_INTERVAL_OPS) {
            opsSinceCleanup.set(0);
            evictExpired(now);
        }
    }

    private void evictExpired(Instant now) {
        for (Map.Entry<String, ExecutionFact> entry : entries.entrySet()) {
            if (now.isAfter(entry.getValue().expiresAt())) {
                entries.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private static String entryKey(String tenantId, String snapshotRef) {
        return tenantId.trim() + ":" + snapshotRef.trim();
    }

    public record ExecutionFact(boolean modelInvoked, boolean degraded, Instant expiresAt) {}

    /** 多节点共享存储端口（如 Redis），允许跨副本共享快照执行事实。 */
    public interface SharedStore {
        void save(String key, ExecutionFact fact, Duration ttl);

        Optional<ExecutionFact> find(String key);
    }
}
