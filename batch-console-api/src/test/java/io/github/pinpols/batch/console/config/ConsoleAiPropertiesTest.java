package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

@DisplayName("控制台人工智能配置项: 供应商,故障转移,领域关键词与附件桶绑定")
class ConsoleAiPropertiesTest {

    @Test
    @DisplayName("供应商名大小写不敏感,同一枚举值均可绑定成功")
    void validProvider_shouldBindCaseInsensitively() {
        ConsoleAiProperties properties = bind("openai");

        assertThat(properties.getProvider()).isEqualTo(ConsoleAiProperties.Provider.OPENAI);
    }

    @Test
    @DisplayName("连字符形式的兼容供应商名,可绑定到对应枚举值")
    void openAiCompatibleProvider_shouldBindWithHyphenatedValue() {
        ConsoleAiProperties properties = bind("openai-compatible");

        assertThat(properties.getProvider()).isEqualTo(ConsoleAiProperties.Provider.OPENAI_COMPATIBLE);
    }

    @Test
    @DisplayName("跨供应商故障转移默认关闭,显式配置后按绑定值开启")
    void crossProviderFailover_shouldBeDisabledByDefaultAndConfigurable() {
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        Binder binder =
                new Binder(new MapConfigurationPropertySource(Map.of("batch.console.ai.failover-enabled", "true")));

        assertThat(defaults.isFailoverEnabled()).isFalse();
        assertThat(binder.bind("batch.console.ai", Bindable.of(ConsoleAiProperties.class))
                        .get()
                        .isFailoverEnabled())
                .isTrue();
    }

    @Test
    @DisplayName("供应商名拼写错误时,绑定失败并指出配置项路径")
    void misspelledProvider_shouldFailBinding() {
        assertThatThrownBy(() -> bind("opeani"))
                .hasMessageContaining("batch.console.ai.provider")
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("默认领域关键词覆盖面,涵盖工程治理的常见提问方向")
    void defaultDomainKeywords_shouldCoverEngineeringGovernanceQuestions() {
        ConsoleAiProperties properties = new ConsoleAiProperties();

        assertThat(properties.getDomainKeywords())
                .contains("readiness", "trivy", "changelog", "dependency", "maven", "docker", "门禁");
    }

    @Test
    @DisplayName("附件存储默认使用独立桶,且允许通过外部配置覆盖")
    void attachmentStorage_shouldUseDedicatedBucketByDefaultAndAllowBinding() {
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        Binder binder = new Binder(new MapConfigurationPropertySource(
                Map.of("batch.console.ai.attachment.storage-bucket", "tenant-ai-attachments")));

        assertThat(defaults.getAttachment().getStorageBucket()).isEqualTo("batch-ai-attachments");
        assertThat(binder.bind("batch.console.ai", Bindable.of(ConsoleAiProperties.class))
                        .get()
                        .getAttachment()
                        .getStorageBucket())
                .isEqualTo("tenant-ai-attachments");
    }

    @Test
    @DisplayName("会话分享配置默认保持 7 天与 32 字节令牌，越界配置在启动校验时拒绝")
    void shareSettings_shouldUseDefaultsAndRejectInvalidBounds() {
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        assertThat(defaults.getShare().getDefaultExpireDays()).isEqualTo(7);
        assertThat(defaults.getShare().getMinExpireDays()).isEqualTo(1);
        assertThat(defaults.getShare().getMaxExpireDays()).isEqualTo(30);
        assertThat(defaults.getShare().getMaxActiveSharesPerConversation()).isEqualTo(20);
        assertThat(defaults.getShare().getTokenBytes()).isEqualTo(32);

        ConsoleAiProperties invalid = new ConsoleAiProperties();
        invalid.getShare().setDefaultExpireDays(60);
        assertThatThrownBy(invalid::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("share settings");
    }

    @Test
    @DisplayName("诊断排序配置默认严格关闭并具备合理隔离边界, 越界配置在启动校验时拒绝")
    void shouldUseDefaultDiagnosisSettingsAndRejectInvalidBounds() {
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        ConsoleAiProperties.Diagnosis diagnosis = defaults.getDiagnosis();
        assertThat(diagnosis.isRankingEnabled()).isFalse();
        assertThat(diagnosis.getMaxConcurrentRankings()).isEqualTo(2);
        assertThat(diagnosis.getRankingTimeout()).isEqualTo(Duration.ofSeconds(8));
        assertThat(diagnosis.getCircuitBreakerFailureThreshold()).isEqualTo(3);
        assertThat(diagnosis.getCircuitBreakerOpenDuration()).isEqualTo(Duration.ofSeconds(60));
        defaults.validateGovernanceSettings();

        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "batch.console.ai.diagnosis.ranking-enabled", "true",
                "batch.console.ai.diagnosis.max-concurrent-rankings", "4",
                "batch.console.ai.diagnosis.ranking-timeout", "12s",
                "batch.console.ai.diagnosis.circuit-breaker-failure-threshold", "5",
                "batch.console.ai.diagnosis.circuit-breaker-open-duration", "120s")));
        ConsoleAiProperties bound = binder.bind("batch.console.ai", Bindable.of(ConsoleAiProperties.class))
                .get();
        assertThat(bound.getDiagnosis().isRankingEnabled()).isTrue();
        assertThat(bound.getDiagnosis().getMaxConcurrentRankings()).isEqualTo(4);
        assertThat(bound.getDiagnosis().getRankingTimeout()).isEqualTo(Duration.ofSeconds(12));
        assertThat(bound.getDiagnosis().getCircuitBreakerFailureThreshold()).isEqualTo(5);
        assertThat(bound.getDiagnosis().getCircuitBreakerOpenDuration()).isEqualTo(Duration.ofSeconds(120));

        ConsoleAiProperties invalidConcurrency = new ConsoleAiProperties();
        invalidConcurrency.getDiagnosis().setMaxConcurrentRankings(17);
        assertThatThrownBy(invalidConcurrency::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("diagnosis settings");

        ConsoleAiProperties invalidTimeout = new ConsoleAiProperties();
        invalidTimeout.getDiagnosis().setRankingTimeout(Duration.ofMillis(500));
        assertThatThrownBy(invalidTimeout::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("diagnosis settings");

        ConsoleAiProperties invalidThreshold = new ConsoleAiProperties();
        invalidThreshold.getDiagnosis().setCircuitBreakerFailureThreshold(21);
        assertThatThrownBy(invalidThreshold::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("diagnosis settings");

        ConsoleAiProperties invalidOpenDuration = new ConsoleAiProperties();
        invalidOpenDuration.getDiagnosis().setCircuitBreakerOpenDuration(Duration.ofSeconds(4));
        assertThatThrownBy(invalidOpenDuration::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("diagnosis settings");
    }

    @Test
    @DisplayName("整轮输入预算与工具输出字符上限具备合理默认值并支持绑定，越界配置在启动校验时拒绝")
    void shouldUseDefaultRetrievalBudgetSettingsAndRejectInvalidBounds() {
        ConsoleAiProperties defaults = new ConsoleAiProperties();
        assertThat(defaults.getMaxTurnInputChars()).isEqualTo(16000);
        assertThat(defaults.getTools().getMaxOutputChars()).isEqualTo(2400);
        defaults.validateGovernanceSettings();

        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "batch.console.ai.max-turn-input-chars", "12000",
                "batch.console.ai.tools.max-output-chars", "1800")));
        ConsoleAiProperties bound = binder.bind("batch.console.ai", Bindable.of(ConsoleAiProperties.class))
                .get();
        assertThat(bound.getMaxTurnInputChars()).isEqualTo(12000);
        assertThat(bound.getTools().getMaxOutputChars()).isEqualTo(1800);
        bound.validateGovernanceSettings();

        ConsoleAiProperties tooSmallTurnBudget = new ConsoleAiProperties();
        tooSmallTurnBudget.setMaxTurnInputChars(1999);
        assertThatThrownBy(tooSmallTurnBudget::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxTurnInputChars");

        ConsoleAiProperties tooLargeTurnBudget = new ConsoleAiProperties();
        tooLargeTurnBudget.setMaxTurnInputChars(64001);
        assertThatThrownBy(tooLargeTurnBudget::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxTurnInputChars");

        ConsoleAiProperties smallerThanPromptBudget = new ConsoleAiProperties();
        smallerThanPromptBudget.setMaxPromptLength(4000);
        smallerThanPromptBudget.setMaxTurnInputChars(2000);
        assertThatThrownBy(smallerThanPromptBudget::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxTurnInputChars")
                .hasMessageContaining("maxPromptLength");

        ConsoleAiProperties tooSmallToolBudget = new ConsoleAiProperties();
        tooSmallToolBudget.getTools().setMaxOutputChars(399);
        assertThatThrownBy(tooSmallToolBudget::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxOutputChars");

        ConsoleAiProperties tooLargeToolBudget = new ConsoleAiProperties();
        tooLargeToolBudget.getTools().setMaxOutputChars(16001);
        assertThatThrownBy(tooLargeToolBudget::validateGovernanceSettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxOutputChars");
    }

    private static ConsoleAiProperties bind(String provider) {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("batch.console.ai.provider", provider)));
        return binder.bind("batch.console.ai", Bindable.of(ConsoleAiProperties.class))
                .get();
    }
}
