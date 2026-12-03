package io.github.pinpols.batch.common.redis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("BatchRedisKeys 实时进度共享缓存键构造单测")
class BatchRedisKeysTest {

    @Test
    @DisplayName("pipelineStageProgress 正确转义租户冒号并兜底空值")
    void shouldBuildPipelineStageProgressKeySafely() {
        assertThat(BatchRedisKeys.pipelineStageProgress("tenant-a", 42L)).isEqualTo("progress:pipeline:tenant-a:42");
        assertThat(BatchRedisKeys.pipelineStageProgress("t:1", null)).isEqualTo("progress:pipeline:t_1:_");
        assertThat(BatchRedisKeys.pipelineStageProgress(" ", 7L)).isEqualTo("progress:pipeline:_:7");
    }
}
