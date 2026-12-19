package io.github.pinpols.batch.console.infrastructure.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeInstanceIdProvider;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeStreamEnvelope;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleSseEvent;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeReplayStore;

@DisplayName("进程内实时事件总线: 回放写入与本地订阅分发")
class InMemoryRealtimeEventBusTest {

    @Test
    @DisplayName("发布事件时写入回放存储并通知全部本机订阅者")
    void shouldAppendReplayAndDispatchToSubscribers() {
        ConsoleRealtimeInstanceIdProvider idProvider = mock(ConsoleRealtimeInstanceIdProvider.class);
        when(idProvider.instanceId()).thenReturn("local-node-1");
        RealtimeReplayStore replayStore = mock(RealtimeReplayStore.class);
        InMemoryRealtimeEventBus bus = new InMemoryRealtimeEventBus(idProvider, replayStore);

        List<ConsoleRealtimeStreamEnvelope> received = new ArrayList<>();
        bus.subscribe(received::add);

        ConsoleSseEvent event = new ConsoleSseEvent(
                "ta", "workflow-runs", "RUN_UPDATED", "101", Map.of("runId", 7), Instant.parse("2026-12-17T00:00:00Z"));
        bus.publish(event);

        assertThat(received).hasSize(1);
        assertThat(received.get(0).originInstanceId()).isEqualTo("local-node-1");
        assertThat(received.get(0).tenantId()).isEqualTo("ta");
        assertThat(received.get(0).stream()).isEqualTo("workflow-runs");
        verify(replayStore).append(received.get(0));
    }

    @Test
    @DisplayName("R7: 内存事件总线搭配内存回放存储完全脱离 Redis 实现发布与游标回放")
    void shouldPublishAndReplayWithoutRedisUsingInMemoryReplayStore() {
        ConsoleRealtimeInstanceIdProvider idProvider = mock(ConsoleRealtimeInstanceIdProvider.class);
        when(idProvider.instanceId()).thenReturn("local-node-1");
        InMemoryRealtimeReplayStore replayStore = new InMemoryRealtimeReplayStore(null);
        InMemoryRealtimeEventBus bus = new InMemoryRealtimeEventBus(idProvider, replayStore);

        bus.publish(new ConsoleSseEvent(
                "ta",
                "workflow-runs",
                "RUN_UPDATED",
                "101",
                Map.of("runId", 1),
                Instant.parse("2026-12-19T00:00:00Z")));
        bus.publish(new ConsoleSseEvent(
                "ta",
                "workflow-runs",
                "RUN_UPDATED",
                "102",
                Map.of("runId", 2),
                Instant.parse("2026-12-19T00:00:01Z")));
        bus.publish(new ConsoleSseEvent(
                "ta",
                "workflow-runs",
                "OTHER_EVENT",
                "103",
                Map.of("runId", 3),
                Instant.parse("2026-12-19T00:00:02Z")));

        RealtimeReplayStore.ReplayBatch batch = replayStore.replay("ta", "workflow-runs", "101", "RUN_UPDATED");
        assertThat(batch.cursorFound()).isTrue();
        assertThat(batch.events()).hasSize(1);
        assertThat(batch.events().get(0).cursor()).isEqualTo("102");

        RealtimeReplayStore.ReplayBatch missing = replayStore.replay("ta", "workflow-runs", "999", null);
        assertThat(missing.cursorFound()).isFalse();
        assertThat(missing.events()).isEmpty();
    }
}
