package io.github.pinpols.batch.console.infrastructure.realtime;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeInstanceIdProvider;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeStreamEnvelope;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleSseEvent;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeEventBus;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeReplayStore;

/**
 * 进程内控制台实时事件总线（B2 端口第二实现）：用于单机或无 Redis 测试场景。
 * 默认不启用（生产与多副本继续走 {@link ConsoleRealtimeRedisPublisher}），仅在显式配置
 * {@code batch.console.realtime.bus=memory} 时生效。
 */
@Service
@ConditionalOnProperty(name = "batch.console.realtime.bus", havingValue = "memory")
@RequiredArgsConstructor
public class InMemoryRealtimeEventBus implements RealtimeEventBus {

    private final ConsoleRealtimeInstanceIdProvider instanceIdProvider;
    private final RealtimeReplayStore replayStore;
    private final List<Consumer<ConsoleRealtimeStreamEnvelope>> subscribers = new CopyOnWriteArrayList<>();

    public void subscribe(Consumer<ConsoleRealtimeStreamEnvelope> subscriber) {
        if (subscriber != null) {
            subscribers.add(subscriber);
        }
    }

    @Override
    public void publish(ConsoleSseEvent event) {
        if (event == null) {
            return;
        }
        String serializedData = event.data() == null ? "" : JsonUtils.toJson(event.data());
        Instant emittedAt = event.emittedAt();
        ConsoleRealtimeStreamEnvelope envelope = new ConsoleRealtimeStreamEnvelope(
                instanceIdProvider.instanceId(),
                event.tenantId(),
                event.stream(),
                event.eventType(),
                event.cursor(),
                false,
                serializedData,
                emittedAt);
        replayStore.append(envelope);
        for (Consumer<ConsoleRealtimeStreamEnvelope> subscriber : subscribers) {
            subscriber.accept(envelope);
        }
    }
}
