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

    @Test
    @DisplayName("Console、配置广播与编排成员键访问器返回稳定字面量")
    void shouldExposeGovernedKeyConstants() {
        assertThat(BatchRedisKeys.consoleTenantConfigUploadPrefix())
                .isEqualTo("batch:console:tenant-config-upload:")
                .isEqualTo(BatchRedisKeys.CONSOLE_TENANT_CONFIG_UPLOAD_PREFIX);
        assertThat(BatchRedisKeys.configInvalidationChannel())
                .isEqualTo("batch:config:invalidation")
                .isEqualTo(BatchRedisKeys.CONFIG_INVALIDATION_CHANNEL);
        assertThat(BatchRedisKeys.consoleOidcAuthRequestPrefix())
                .isEqualTo("batch:console:oidc:auth-request:")
                .isEqualTo(BatchRedisKeys.CONSOLE_OIDC_AUTH_REQUEST_PREFIX);
        assertThat(BatchRedisKeys.consoleRealtimeChannel())
                .isEqualTo("batch:console:realtime")
                .isEqualTo(BatchRedisKeys.CONSOLE_REALTIME_CHANNEL);
        assertThat(BatchRedisKeys.consoleRealtimeBufferPrefix())
                .isEqualTo("batch:console:realtime:buffer:")
                .isEqualTo(BatchRedisKeys.CONSOLE_REALTIME_BUFFER_PREFIX);
        assertThat(BatchRedisKeys.consoleAuthSessionPrefix())
                .isEqualTo("batch:console:auth:session:")
                .isEqualTo(BatchRedisKeys.CONSOLE_AUTH_SESSION_PREFIX);
        assertThat(BatchRedisKeys.orchestratorMembers())
                .isEqualTo("batch:orchestrator:members")
                .isEqualTo(BatchRedisKeys.ORCHESTRATOR_MEMBERS);
    }
}
