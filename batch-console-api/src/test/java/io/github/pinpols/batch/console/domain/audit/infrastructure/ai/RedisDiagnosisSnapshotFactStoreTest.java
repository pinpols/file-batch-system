package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisSnapshotRegistry;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@DisplayName("诊断快照执行事实 Redis 共享存储:读写失败降级且日志 key 净化")
class RedisDiagnosisSnapshotFactStoreTest {

    private static final String KEY_WITH_NEWLINE = "snapshot-1\nforged-line";

    private ValueOperations<String, String> valueOps;
    private RedisDiagnosisSnapshotFactStore store;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        store = new RedisDiagnosisSnapshotFactStore(redisTemplate);

        logger = (Logger) LoggerFactory.getLogger(RedisDiagnosisSnapshotFactStore.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("写入失败时吞掉异常并输出净化后的 Redis key")
    void shouldSwallowFailureAndSanitizeKey_whenPersistingFails() {
        doThrow(new RuntimeException("redis down\nforged-exception"))
                .when(valueOps)
                .set(anyString(), anyString(), any(Duration.class));
        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact fact = new ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact(
                true, false, Instant.now().plusSeconds(60));

        assertThatCode(() -> store.save(KEY_WITH_NEWLINE, fact, Duration.ofSeconds(30)))
                .doesNotThrowAnyException();

        assertThat(singleLogMessage())
                .contains("key=")
                .contains("snapshot-1_forged-line")
                .contains("RuntimeException: redis down forged-exception")
                .doesNotContain("\n")
                .doesNotContain("\r");
        assertThat(singleLogEvent().getThrowableProxy()).isNull();
    }

    @Test
    @DisplayName("读取失败时返回空并输出净化后的 Redis key")
    void shouldReturnEmptyAndSanitizeKey_whenReadingFails() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down\nforged-exception"));

        assertThat(store.find(KEY_WITH_NEWLINE)).isEmpty();

        assertThat(singleLogMessage())
                .contains("key=")
                .contains("snapshot-1_forged-line")
                .contains("RuntimeException: redis down forged-exception")
                .doesNotContain("\n")
                .doesNotContain("\r");
        assertThat(singleLogEvent().getThrowableProxy()).isNull();
    }

    private ILoggingEvent singleLogEvent() {
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0);
    }

    private String singleLogMessage() {
        return singleLogEvent().getFormattedMessage();
    }
}
