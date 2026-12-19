package io.github.pinpols.batch.console.infrastructure.realtime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.redis.BatchRedisNamespace;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.config.ConsoleRealtimeProperties;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeMetrics;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeStreamEnvelope;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeReplayStore;

@Service
@ConditionalOnProperty(name = "batch.console.realtime.bus", havingValue = "redis", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class ConsoleRealtimeReplayStore implements RealtimeReplayStore {

    private static final String KEY_PREFIX = BatchRedisKeys.CONSOLE_REALTIME_BUFFER_PREFIX;

    private final StringRedisTemplate redisTemplate;
    private final BatchRedisNamespace redisNamespace;
    private final ConsoleRealtimeProperties realtimeProperties;
    private final ConsoleRealtimeMetrics realtimeMetrics;

    @Override
    public void append(ConsoleRealtimeStreamEnvelope envelope) {
        boolean envelopeIsIncomplete = envelope == null
                || envelope.tenantId() == null
                || envelope.stream() == null
                || envelope.cursor() == null;
        if (envelopeIsIncomplete) {
            return;
        }
        String key = redisNamespace.key(bufferKey(envelope.tenantId(), envelope.stream()));
        String payload = JsonUtils.toJson(envelope);
        long maxEntries = realtimeProperties.getReplayMaxEntries();
        long ttlSeconds = realtimeProperties.getReplayTtl() != null
                        && !realtimeProperties.getReplayTtl().isZero()
                        && !realtimeProperties.getReplayTtl().isNegative()
                ? realtimeProperties.getReplayTtl().getSeconds()
                : 0L;
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            connection.listCommands().rPush(keyBytes, payloadBytes);
            if (maxEntries > 0) {
                connection.listCommands().lTrim(keyBytes, -maxEntries, -1);
            }
            if (ttlSeconds > 0) {
                connection.keyCommands().expire(keyBytes, ttlSeconds);
            }
            return null;
        });
    }

    @Override
    public ReplayBatch replay(String tenantId, String stream, String afterCursor, String eventType) {
        boolean replayRequestIsIncomplete = tenantId == null
                || tenantId.isBlank()
                || stream == null
                || stream.isBlank()
                || EmptyValues.isBlank(afterCursor);
        if (replayRequestIsIncomplete) {
            return new ReplayBatch(List.of(), true);
        }
        // P1(2026-05-23 audit):读端按写端 replayMaxEntries 上限截断,避免配置漂移或被旁路写入造成
        //   LRANGE 0 -1 拉全量大列表导致 SSE 线程 GC 抖动。后续 cursor 匹配仍按截断后的窗口判定。
        long maxEntries = realtimeProperties.getReplayMaxEntries();
        long endIndex = maxEntries > 0 ? maxEntries - 1 : -1L;
        List<String> rawEntries = redisTemplate.opsForList().range(bufferKey(tenantId, stream), 0, endIndex);
        if (EmptyValues.isEmpty(rawEntries)) {
            return new ReplayBatch(List.of(), false);
        }
        List<ConsoleRealtimeStreamEnvelope> envelopes = decodeReplayEntries(tenantId, stream, rawEntries);
        if (envelopes.isEmpty()) {
            return new ReplayBatch(List.of(), false);
        }

        int cursorIndex = findCursorIndex(envelopes, afterCursor);
        List<ConsoleRealtimeStreamEnvelope> result = eventsAfterCursor(envelopes, cursorIndex, eventType);
        return new ReplayBatch(Collections.unmodifiableList(result), cursorIndex >= 0);
    }

    private static List<ConsoleRealtimeStreamEnvelope> eventsAfterCursor(
            List<ConsoleRealtimeStreamEnvelope> envelopes, int cursorIndex, String eventType) {
        List<ConsoleRealtimeStreamEnvelope> result = new ArrayList<>();
        int startIndex = cursorIndex >= 0 ? cursorIndex + 1 : 0;
        for (int index = startIndex; index < envelopes.size(); index++) {
            ConsoleRealtimeStreamEnvelope envelope = envelopes.get(index);
            boolean eventTypeDoesNotMatchFilter =
                    EmptyValues.isNotBlank(eventType) && !eventType.equals(envelope.eventType());
            if (eventTypeDoesNotMatchFilter) {
                continue;
            }
            result.add(envelope);
        }
        return result;
    }

    private static int findCursorIndex(List<ConsoleRealtimeStreamEnvelope> envelopes, String afterCursor) {
        int cursorIndex = -1;
        for (int index = 0; index < envelopes.size(); index++) {
            if (afterCursor.equals(envelopes.get(index).cursor())) {
                cursorIndex = index;
                break;
            }
        }
        return cursorIndex;
    }

    private List<ConsoleRealtimeStreamEnvelope> decodeReplayEntries(
            String tenantId, String stream, List<String> rawEntries) {
        List<ConsoleRealtimeStreamEnvelope> envelopes = new ArrayList<>(rawEntries.size());
        for (String raw : rawEntries) {
            try {
                ConsoleRealtimeStreamEnvelope envelope = JsonUtils.fromJson(raw, ConsoleRealtimeStreamEnvelope.class);
                if (envelope != null) {
                    envelopes.add(envelope);
                }
            } catch (Exception exception) {
                log.warn(
                        "console realtime replay buffer decode failed: tenantId={}, stream={}",
                        logValue(tenantId),
                        logValue(stream),
                        exception);
                realtimeMetrics.recordReplayDecodeFailure(stream);
            }
        }
        return envelopes;
    }

    private String bufferKey(String tenantId, String stream) {
        return KEY_PREFIX + tenantId + ":" + stream;
    }

    private static String logValue(String value) {
        return value == null ? "" : value.replace('\r', '_').replace('\n', '_');
    }
}
