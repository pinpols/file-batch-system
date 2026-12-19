package io.github.pinpols.batch.console.infrastructure.realtime;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleRealtimeProperties;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeStreamEnvelope;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeReplayStore;

/**
 * 进程内 SSE 断线回放存储实现（与 {@link InMemoryRealtimeEventBus} 配套）。
 *
 * <p>当 {@code batch.console.realtime.bus=memory} 时生效，完全不依赖 Redis，按租户与流名称维护有界 FIFO 回放缓冲。
 */
@Service
@ConditionalOnProperty(name = "batch.console.realtime.bus", havingValue = "memory")
public class InMemoryRealtimeReplayStore implements RealtimeReplayStore {

    private static final int DEFAULT_MAX_ENTRIES = 200;
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    private final ConsoleRealtimeProperties realtimeProperties;
    private final ConcurrentHashMap<String, Deque<BufferedEnvelope>> buffers = new ConcurrentHashMap<>();

    public InMemoryRealtimeReplayStore(ConsoleRealtimeProperties realtimeProperties) {
        this.realtimeProperties = realtimeProperties;
    }

    @Override
    public void append(ConsoleRealtimeStreamEnvelope envelope) {
        boolean incomplete = envelope == null
                || EmptyValues.isBlank(envelope.tenantId())
                || EmptyValues.isBlank(envelope.stream())
                || EmptyValues.isBlank(envelope.cursor());
        if (incomplete) {
            return;
        }
        String key = bufferKey(envelope.tenantId(), envelope.stream());
        Instant now = Instant.now();
        int maxEntries = resolveMaxEntries();
        Duration ttl = resolveTtl();
        Deque<BufferedEnvelope> deque = buffers.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (deque) {
            evictExpired(deque, now, ttl);
            deque.addLast(new BufferedEnvelope(envelope, now));
            while (deque.size() > maxEntries) {
                deque.removeFirst();
            }
        }
    }

    @Override
    public ReplayBatch replay(String tenantId, String stream, String afterCursor, String eventType) {
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(stream) || EmptyValues.isBlank(afterCursor)) {
            return new ReplayBatch(List.of(), false);
        }
        Deque<BufferedEnvelope> deque = buffers.get(bufferKey(tenantId, stream));
        if (deque == null) {
            return new ReplayBatch(List.of(), false);
        }
        Instant now = Instant.now();
        Duration ttl = resolveTtl();
        List<ConsoleRealtimeStreamEnvelope> snapshot;
        synchronized (deque) {
            evictExpired(deque, now, ttl);
            if (EmptyValues.isEmpty(deque)) {
                buffers.remove(bufferKey(tenantId, stream), deque);
                return new ReplayBatch(List.of(), false);
            }
            snapshot = new ArrayList<>(deque.size());
            for (BufferedEnvelope item : deque) {
                snapshot.add(item.envelope());
            }
        }
        int cursorIndex = -1;
        for (int i = 0; i < snapshot.size(); i++) {
            if (afterCursor.equals(snapshot.get(i).cursor())) {
                cursorIndex = i;
                break;
            }
        }
        if (cursorIndex < 0) {
            return new ReplayBatch(List.of(), false);
        }
        List<ConsoleRealtimeStreamEnvelope> replayed = new ArrayList<>();
        for (int i = cursorIndex + 1; i < snapshot.size(); i++) {
            ConsoleRealtimeStreamEnvelope item = snapshot.get(i);
            boolean matchesType = EmptyValues.isBlank(eventType) || eventType.equals(item.eventType());
            if (matchesType) {
                replayed.add(item);
            }
        }
        return new ReplayBatch(List.copyOf(replayed), true);
    }

    private int resolveMaxEntries() {
        if (realtimeProperties == null || realtimeProperties.getReplayMaxEntries() <= 0) {
            return DEFAULT_MAX_ENTRIES;
        }
        return (int) Math.min(Integer.MAX_VALUE, realtimeProperties.getReplayMaxEntries());
    }

    private Duration resolveTtl() {
        if (realtimeProperties == null
                || realtimeProperties.getReplayTtl() == null
                || realtimeProperties.getReplayTtl().isZero()
                || realtimeProperties.getReplayTtl().isNegative()) {
            return DEFAULT_TTL;
        }
        return realtimeProperties.getReplayTtl();
    }

    private static void evictExpired(Deque<BufferedEnvelope> deque, Instant now, Duration ttl) {
        Instant cutoff = now.minus(ttl);
        while (EmptyValues.isNotEmpty(deque) && deque.peekFirst().recordedAt().isBefore(cutoff)) {
            deque.removeFirst();
        }
    }

    private static String bufferKey(String tenantId, String stream) {
        return tenantId + ":" + stream;
    }

    private record BufferedEnvelope(ConsoleRealtimeStreamEnvelope envelope, Instant recordedAt) {}
}
