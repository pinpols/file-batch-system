package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 单元测试：{@link ReplicaLagMonitor}.
 *
 * <p>覆盖：sampleReplayLag 成功 / SQLException 失败时 gauge 行为、gauge 注册、metric name 正确性。 不覆盖
 * ScheduledExecutorService 自身的调度循环（属 JDK 已验证组件）。
 */
@DisplayName("只读副本延迟监控: 指标注册,采样成功与异常回退")
class ReplicaLagMonitorTest {

    private DataSource primary;
    private Connection conn;
    private PreparedStatement ps;
    private ResultSet rs;
    private PreparedStatement observabilityPs;
    private ResultSet observabilityRs;
    private SimpleMeterRegistry meterRegistry;
    private ObjectProvider<MeterRegistry> meterRegistryProvider;
    private ReplicaLagMonitor monitor;

    @BeforeEach
    void setUp() throws SQLException {
        primary = mock(DataSource.class);
        conn = mock(Connection.class);
        ps = mock(PreparedStatement.class);
        rs = mock(ResultSet.class);
        observabilityPs = mock(PreparedStatement.class);
        observabilityRs = mock(ResultSet.class);
        lenient().when(primary.getConnection()).thenReturn(conn);
        lenient().when(conn.prepareStatement(anyString())).thenReturn(ps);
        lenient().when(ps.executeQuery()).thenReturn(rs);
        lenient()
                .when(conn.prepareStatement(ReplicaLagMonitor.OBSERVABILITY_QUERY))
                .thenReturn(observabilityPs);
        lenient().when(observabilityPs.executeQuery()).thenReturn(observabilityRs);
        lenient().when(observabilityRs.next()).thenReturn(true);
        lenient().when(observabilityRs.getBoolean(1)).thenReturn(true);

        meterRegistry = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        lenient().when(provider.getIfAvailable()).thenReturn(meterRegistry);
        meterRegistryProvider = provider;

        monitor = new ReplicaLagMonitor(primary, provider, new ReplicaLagMonitorProperties());
    }

    @Test
    @DisplayName("启动后注册副本延迟指标,初始观测值为负数表示尚未采样")
    void shouldRegisterGaugeWithExpectedName() {
        assertThat(meterRegistry
                        .find("batch.console.replica.replay_lag_seconds")
                        .gauge())
                .isNotNull();
        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0); // 初始值
    }

    @Test
    @DisplayName("采样成功时,当前延迟与指标值同步刷新为查询结果")
    void shouldUpdateGaugeOnSuccessfulSample() throws SQLException {
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(1.42);

        monitor.sampleReplayLag();

        assertThat(monitor.currentLagSeconds()).isEqualTo(1.42);
        assertThat(meterRegistry
                        .find("batch.console.replica.replay_lag_seconds")
                        .gauge()
                        .value())
                .isEqualTo(1.42);
    }

    @Test
    @DisplayName("复制视图无数据行但聚合查询仍返回一行时,延迟按零处理")
    void shouldHandleEmptyReplicationView() throws SQLException {
        // pg_stat_replication 没行（无 streaming replica）→ COALESCE 返回 0；ResultSet 仍有 1 行（聚合查询）
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(0.0);

        monitor.sampleReplayLag();

        assertThat(monitor.currentLagSeconds()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("建连抛出数据库异常时,延迟回退为负数占位值")
    void shouldFallBackToMinusOneOnSqlException() throws SQLException {
        when(primary.getConnection()).thenThrow(new SQLException("connection refused", "08001"));

        // 先模拟一次成功
        monitor.sampleReplayLag();
        // gauge 应仍为 -1（initial），因为 SQLException 导致重置为 -1
        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);
    }

    @Test
    @DisplayName("结果集读取抛出运行时异常时,延迟回退为负数占位值")
    void shouldFallBackToMinusOneOnRuntimeException() throws SQLException {
        when(rs.next()).thenThrow(new RuntimeException("driver bug"));

        monitor.sampleReplayLag();

        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);
    }

    @Test
    @DisplayName("首次采样失败后,下一次采样恢复正常并刷新延迟")
    void shouldRecoverFromTransientFailureOnNextSample() throws SQLException {
        // 第一次失败
        when(primary.getConnection())
                .thenThrow(new SQLException("blip", "08001"))
                .thenReturn(conn);
        monitor.sampleReplayLag();
        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);

        // 第二次成功
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(0.3);
        monitor.sampleReplayLag();

        assertThat(monitor.currentLagSeconds()).isEqualTo(0.3);
    }

    @Test
    @DisplayName("容器关闭事件到达后,采样直接跳过且不再获取连接")
    void shouldSkipSamplingAfterContextClosed() throws SQLException {
        monitor.stopOnContextClosed(new ContextClosedEvent(new StaticApplicationContext()));

        monitor.sampleReplayLag();

        verify(primary, never()).getConnection();
        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);
    }

    @Test
    @DisplayName("账号不可观测复制状态时,指标保持 -1、不查询复制视图且不隔离副本")
    void shouldNotQuarantineWhenReplicationIsNotObservable() throws SQLException {
        when(observabilityRs.getBoolean(1)).thenReturn(false);
        ReadReplicaRoutingDataSource routingDataSource = mock(ReadReplicaRoutingDataSource.class);
        monitor.enableLagAwareQuarantine(routingDataSource, 60);

        monitor.sampleReplayLag();

        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);
        assertThat(monitor.currentReplicaCount()).isEqualTo(-1);
        verify(ps, never()).executeQuery();
        verify(routingDataSource, never()).markQuarantined(anyString());
    }

    @Test
    @DisplayName("运行期补齐复制观测权限后,下一次采样恢复延迟监控")
    void shouldResumeAfterObservabilityGranted() throws SQLException {
        when(observabilityRs.getBoolean(1)).thenReturn(false, true);
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(1.2);

        monitor.sampleReplayLag();
        assertThat(monitor.currentLagSeconds()).isEqualTo(-1.0);

        monitor.sampleReplayLag();
        assertThat(monitor.currentLagSeconds()).isEqualTo(1.2);
    }

    @Test
    @DisplayName("可观测但无 streaming replica 且开关默认为真时隔离副本")
    void shouldQuarantineWhenNoStreamingReplicasByDefault() throws SQLException {
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(0.0);
        when(rs.getInt(2)).thenReturn(0);
        ReadReplicaRoutingDataSource routingDataSource = mock(ReadReplicaRoutingDataSource.class);
        monitor.enableLagAwareQuarantine(routingDataSource, 60);

        monitor.sampleReplayLag();

        assertThat(monitor.currentReplicaCount()).isZero();
        verify(routingDataSource).markQuarantined("no_streaming_replicas");
    }

    @Test
    @DisplayName("quarantine-on-no-streaming-replicas=false 时无副本不隔离,保留副本路由")
    void shouldKeepReplicaRoutingWhenNoStreamingQuarantineDisabled() throws SQLException {
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(0.0);
        when(rs.getInt(2)).thenReturn(0);
        ReplicaLagMonitorProperties properties = new ReplicaLagMonitorProperties();
        properties.setQuarantineOnNoStreamingReplicas(false);
        ReplicaLagMonitor localMonitor = new ReplicaLagMonitor(primary, meterRegistryProvider, properties);
        ReadReplicaRoutingDataSource routingDataSource = mock(ReadReplicaRoutingDataSource.class);
        localMonitor.enableLagAwareQuarantine(routingDataSource, 60);

        localMonitor.sampleReplayLag();

        verify(routingDataSource, never()).markQuarantined(anyString());
    }

    @Test
    @DisplayName("可观测且延迟超过阈值时按 lag_exceeded 隔离副本")
    void shouldQuarantineWhenLagExceedsThreshold() throws SQLException {
        when(rs.next()).thenReturn(true);
        when(rs.getDouble(1)).thenReturn(120.0);
        when(rs.getInt(2)).thenReturn(1);
        ReadReplicaRoutingDataSource routingDataSource = mock(ReadReplicaRoutingDataSource.class);
        monitor.enableLagAwareQuarantine(routingDataSource, 60);

        monitor.sampleReplayLag();

        verify(routingDataSource).markQuarantined("lag_exceeded");
    }
}
