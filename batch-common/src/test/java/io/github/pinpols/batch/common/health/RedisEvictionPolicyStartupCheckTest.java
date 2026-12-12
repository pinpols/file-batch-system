package io.github.pinpols.batch.common.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisServerCommands;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@DisplayName("Redis 驱逐策略启动自检:noeviction 通过、可驱逐策略告警、命令不可用时只记录不阻断")
class RedisEvictionPolicyStartupCheckTest {

    private RedisConnectionFactory connectionFactory;
    private RedisConnection connection;
    private RedisServerCommands serverCommands;
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() throws Exception {
        connectionFactory = mock(RedisConnectionFactory.class);
        connection = mock(RedisConnection.class);
        serverCommands = mock(RedisServerCommands.class);
        when(connectionFactory.getConnection()).thenReturn(connection);
        when(connection.serverCommands()).thenReturn(serverCommands);

        logger = (Logger) LoggerFactory.getLogger(RedisEvictionPolicyStartupCheck.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
    }

    @Test
    @DisplayName("noeviction 时输出自检通过日志")
    void shouldPassWhenNoEviction() {
        stubPolicy("noeviction");

        new RedisEvictionPolicyStartupCheck(connectionFactory).run(null);

        assertThat(messages()).anyMatch(message -> message.contains("self-check passed"));
        assertThat(messages()).noneMatch(message -> message.contains("unsafe"));
    }

    @Test
    @DisplayName("volatile-lru 等可驱逐策略输出告警并指出策略值")
    void shouldWarnWhenEvictionPolicyIsUnsafe() {
        stubPolicy("volatile-lru");

        new RedisEvictionPolicyStartupCheck(connectionFactory).run(null);

        assertThat(messages()).anyMatch(message -> message.contains("unsafe") && message.contains("volatile-lru"));
    }

    @Test
    @DisplayName("CONFIG 命令被禁用或连接失败时不抛异常,只记录无法确认")
    void shouldNotFailWhenConfigCommandIsUnavailable() {
        when(serverCommands.getConfig(RedisEvictionPolicyStartupCheck.POLICY_KEY))
                .thenThrow(new RedisSystemException(
                        "ERR unknown command 'CONFIG'", new IllegalStateException("unsupported")));

        assertThatCode(() -> new RedisEvictionPolicyStartupCheck(connectionFactory).run(null))
                .doesNotThrowAnyException();
        assertThat(messages()).anyMatch(message -> message.contains("unavailable"));
    }

    @Test
    @DisplayName("查询结果缺少配置键时提示需人工核对")
    void shouldReportUnconfirmedWhenPolicyMissing() {
        when(serverCommands.getConfig(RedisEvictionPolicyStartupCheck.POLICY_KEY))
                .thenReturn(new Properties());

        new RedisEvictionPolicyStartupCheck(connectionFactory).run(null);

        assertThat(messages()).anyMatch(message -> message.contains("could not read"));
    }

    private void stubPolicy(String policy) {
        Properties properties = new Properties();
        properties.setProperty(RedisEvictionPolicyStartupCheck.POLICY_KEY, policy);
        when(serverCommands.getConfig(RedisEvictionPolicyStartupCheck.POLICY_KEY))
                .thenReturn(properties);
    }

    private List<String> messages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
