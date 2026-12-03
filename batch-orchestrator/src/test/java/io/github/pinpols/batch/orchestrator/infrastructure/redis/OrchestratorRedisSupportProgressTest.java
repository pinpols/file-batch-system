package io.github.pinpols.batch.orchestrator.infrastructure.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

@DisplayName("OrchestratorRedisSupport 批量 Hash 读取、字段操作与 JSON 序列化单测")
class OrchestratorRedisSupportProgressTest {

    private record SamplePayload(String stage, long rows) {}

    @Test
    @DisplayName("entriesBatchOrNull 批量解包 Hash 并在 Redis 故障时返回 null 以便降级")
    void shouldReadBatchHashesAndReturnNullOnRedisFailure() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        OrchestratorRedisSupport support = new OrchestratorRedisSupport(template, new ObjectMapper());

        assertThat(support.entriesBatchOrNull(List.of())).isEmpty();

        when(template.executePipelined(any(RedisCallback.class))).thenReturn(List.of(Map.of("k1", "v1"), "non-map"));
        List<Map<Object, Object>> batch = support.entriesBatchOrNull(List.of("progress:1", "progress:2"));
        assertThat(batch).hasSize(2);
        assertThat(batch.getFirst()).containsEntry("k1", "v1");
        assertThat(batch.get(1)).isEmpty();

        when(template.executePipelined(any(RedisCallback.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));
        assertThat(support.entriesBatchOrNull(List.of("progress:1"))).isNull();
    }

    @Test
    @DisplayName("单字段 Hash 读写删与 JSON 编解码覆盖正常、空值与坏 JSON 场景")
    void shouldHandleHashFieldOpsAndJsonCodec() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(template.opsForHash()).thenReturn(hashOps);
        when(hashOps.get("progress:1", "f1")).thenReturn("{\"stage\":\"LOAD\",\"rows\":10}");

        OrchestratorRedisSupport support = new OrchestratorRedisSupport(template, new ObjectMapper());
        String raw = support.getHashField("progress:1", "f1");
        assertThat(raw).isEqualTo("{\"stage\":\"LOAD\",\"rows\":10}");

        support.deleteHashField("progress:1", "f1");
        verify(hashOps).delete("progress:1", "f1");

        String json = support.serializeJson(new SamplePayload("LOAD", 42L));
        SamplePayload decoded = support.deserializeJson(json, SamplePayload.class);
        assertThat(decoded).isEqualTo(new SamplePayload("LOAD", 42L));
        assertThat(support.deserializeJson(" ", SamplePayload.class)).isNull();
        assertThat(support.deserializeJson("{broken", SamplePayload.class)).isNull();
    }
}
