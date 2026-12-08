package io.github.pinpols.batch.worker.dispatchs.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchReceiptPollProperties;
import io.github.pinpols.batch.worker.dispatchs.domain.PendingReceiptPollRow;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollAckParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollClaimByIdsParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollDeferParam;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** 单元测试：{@link DispatchReceiptPollScheduler#poll()} 的互斥与守卫行为。 */
@DisplayName("回执轮询调度:开关与停机守卫、待轮询行缺失字段的跳过,以及瞬时连通性失败分类")
class DispatchReceiptPollSchedulerTest {

    private DispatchReceiptPollProperties properties;
    private FileDispatchRepository fileDispatchRepository;
    private PlatformFileRecordRepository fileRecords;
    private BatchSecurityProperties securityProperties;
    private DispatchReceiptPollScheduler scheduler;

    @BeforeEach
    void setUp() {
        properties = new DispatchReceiptPollProperties();
        fileDispatchRepository = mock(FileDispatchRepository.class);
        fileRecords = mock(PlatformFileRecordRepository.class);
        securityProperties = new BatchSecurityProperties();
        scheduler = new DispatchReceiptPollScheduler(
                properties,
                fileDispatchRepository,
                new ObjectMapper(),
                fileRecords,
                new SimpleMeterRegistry(),
                securityProperties,
                new NoopTransactionManager());
        scheduler.initializeMeters();
    }

    @Test
    @DisplayName("轮询开关关闭时,不查询任何待轮询行")
    void shouldSkipPollingWhenDisabled() {
        properties.setEnabled(false);

        scheduler.poll();

        verify(fileDispatchRepository, never()).selectReceiptPollCandidateIds(anyInt(), anyLong());
    }

    @Test
    @DisplayName("上下文关闭事件之后再触发轮询,不再查询任何待轮询行")
    void shouldSkipPollingAfterContextClosed() {
        properties.setEnabled(true);

        scheduler.stopOnContextClosed(new ContextClosedEvent(new StaticApplicationContext()));
        scheduler.poll();

        verify(fileDispatchRepository, never()).selectReceiptPollCandidateIds(anyInt(), anyLong());
    }

    @Test
    @DisplayName("无待轮询行时只查询一次列表,不加载任何渠道配置")
    void shouldDoNothingWhenNoPendingRows() {
        properties.setEnabled(true);
        stubClaim(List.of());

        scheduler.poll();

        verify(fileDispatchRepository).selectReceiptPollCandidateIds(anyInt(), anyLong());
        verify(fileDispatchRepository, never()).loadChannel(anyString(), anyString());
    }

    @Test
    @DisplayName("待轮询行缺文件号时跳过该行,不加载渠道配置")
    void shouldSkipRowWhenFileIdIsNull() {
        properties.setEnabled(true);
        // 有意不放 file_id
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", null, "CH1", "req-001", 0);
        stubClaim(List.of(row));

        scheduler.poll();

        verify(fileDispatchRepository, never()).loadChannel(anyString(), anyString());
    }

    @Test
    @DisplayName("待轮询行渠道号为空时跳过该行,不加载渠道配置")
    void shouldSkipRowWhenChannelCodeIsBlank() {
        properties.setEnabled(true);
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", 100L, "", "req-001", 0);
        stubClaim(List.of(row));

        scheduler.poll();

        verify(fileDispatchRepository, never()).loadChannel(anyString(), anyString());
    }

    @Test
    @DisplayName("待轮询行外部请求号为空时跳过该行,不加载渠道配置")
    void shouldSkipRowWhenExternalRequestIdIsNull() {
        properties.setEnabled(true);
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", 200L, "CH1", null, 0);
        stubClaim(List.of(row));

        scheduler.poll();

        verify(fileDispatchRepository, never()).loadChannel(anyString(), anyString());
    }

    @Test
    @DisplayName("渠道查不到时只查询一次渠道,不把该行标记为已确认")
    void shouldSkipRowWhenChannelNotFound() {
        properties.setEnabled(true);
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", 300L, "NONEXISTENT", "req-999", 0);
        stubClaim(List.of(row));
        when(fileDispatchRepository.loadChannel("t1", "NONEXISTENT")).thenReturn(Map.of());

        scheduler.poll();

        verify(fileDispatchRepository).loadChannel("t1", "NONEXISTENT");
        verify(fileDispatchRepository, never()).markReceiptPollAcked(any(FileDispatchReceiptPollAckParam.class));
    }

    @Test
    @DisplayName("渠道未配置回执轮询地址时,不把该行标记为已确认")
    void shouldSkipRowWhenPollUrlNotConfigured() {
        properties.setEnabled(true);
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", 400L, "CH1", "req-123", 0);
        stubClaim(List.of(row));
        // channel 配置没有 receipt_poll_url
        when(fileDispatchRepository.loadChannel("t1", "CH1"))
                .thenReturn(Map.of(
                        "channel_code", "CH1",
                        "channel_type", "API"));

        scheduler.poll();

        verify(fileDispatchRepository, never()).markReceiptPollAcked(any(FileDispatchReceiptPollAckParam.class));
    }

    @Test
    @DisplayName("调用超时与预算都被夹在锁余量内,零超时退化为最小值")
    void shouldClampCallTimeoutAndBudgetToLockDeadline() {
        properties.setRoundBudgetMillis(240_000L);
        assertThat(scheduler.effectiveBudgetMillis(30_000L)).isEqualTo(150_000L);

        properties.setRoundBudgetMillis(10_000L);
        assertThat(scheduler.effectiveBudgetMillis(30_000L)).isEqualTo(35_000L);

        // 超长调用被压到 120s，预算仍不超过 150s。
        properties.setCallTimeoutMillis(200_000L);
        assertThat(scheduler.effectiveCallTimeoutMillis()).isEqualTo(120_000L);
        properties.setRoundBudgetMillis(240_000L);
        assertThat(scheduler.effectiveBudgetMillis(scheduler.effectiveCallTimeoutMillis()))
                .isEqualTo(150_000L);

        // 零/负超时退化为 1s。
        properties.setCallTimeoutMillis(0L);
        assertThat(scheduler.effectiveCallTimeoutMillis()).isEqualTo(1_000L);
    }

    @Test
    @DisplayName("预算短于单次调用超时时仍领取一行,避免每轮都不领取")
    void shouldClaimOneRow_whenBudgetShorterThanCallTimeout() {
        properties.setEnabled(true);
        properties.setRoundBudgetMillis(1L);
        properties.setCallTimeoutMillis(30_000L);
        stubClaim(List.of());

        scheduler.poll();

        verify(fileDispatchRepository).selectReceiptPollCandidateIds(eq(1), anyLong());
    }

    @Test
    @DisplayName("领取租约至少覆盖整批行的最坏查询耗时")
    void shouldUseLeaseCoveringWholeChunk() {
        properties.setEnabled(true);
        properties.setClaimLeaseSeconds(10L);
        properties.setClaimChunkSize(1);
        properties.setCallTimeoutMillis(30_000L);
        PendingReceiptPollRow row = new PendingReceiptPollRow("t1", 500L, "CH1", "req-lease", 1);
        stubClaim(List.of(row));
        when(fileDispatchRepository.loadChannel("t1", "CH1")).thenReturn(Map.of());

        scheduler.poll();

        ArgumentCaptor<FileDispatchReceiptPollClaimByIdsParam> claims =
                ArgumentCaptor.forClass(FileDispatchReceiptPollClaimByIdsParam.class);
        verify(fileDispatchRepository, atLeastOnce()).claimReceiptPollByIds(claims.capture());
        assertThat(claims.getAllValues()).allMatch(claim -> claim.claimLeaseSeconds() >= 35L);
    }

    @Test
    @DisplayName("批处理中途停机时,尚未开始查询的行按本轮领取标识立即释放")
    void shouldReleaseUnstartedClaims_whenStoppingMidBatch() {
        properties.setEnabled(true);
        properties.setClaimChunkSize(4);
        PendingReceiptPollRow first = new PendingReceiptPollRow("t1", 600L, "CH1", "req-1", 1);
        PendingReceiptPollRow second = new PendingReceiptPollRow("t1", 601L, "CH1", "req-2", 1);
        stubClaim(List.of(first, second));
        when(fileDispatchRepository.loadChannel("t1", "CH1")).thenAnswer(invocation -> {
            scheduler.stopOnContextClosed(new ContextClosedEvent(new StaticApplicationContext()));
            return Map.of();
        });

        scheduler.poll();

        ArgumentCaptor<FileDispatchReceiptPollDeferParam> deferred =
                ArgumentCaptor.forClass(FileDispatchReceiptPollDeferParam.class);
        verify(fileDispatchRepository).deferReceiptPoll(deferred.capture());
        assertThat(deferred.getValue()).satisfies(update -> {
            assertThat(update.fileId()).isEqualTo(600L);
            assertThat(update.externalRequestId()).isEqualTo("req-1");
            assertThat(update.dispatchAttempt()).isEqualTo(1);
            assertThat(update.claimToken()).isNotBlank();
        });
        verify(fileDispatchRepository).releaseReceiptPoll(eq("t1"), eq(601L), eq("CH1"), anyString());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("acknowledgedResponses")
    @DisplayName("三种回执确认格式均推进分发记录和文件状态")
    void shouldMarkAcknowledgedReceipt(String scenario, String responseBody) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/receipt", exchange -> {
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try {
            properties.setEnabled(true);
            securityProperties.setBypassMode(true);
            PendingReceiptPollRow row = new PendingReceiptPollRow("tenant-1", 42L, "channel-1", "req-1", 1);
            stubClaim(List.of(row));
            String pollUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/receipt";
            when(fileDispatchRepository.loadChannel("tenant-1", "channel-1"))
                    .thenReturn(Map.of("receipt_poll_url", pollUrl));
            when(fileDispatchRepository.markReceiptPollAcked(any())).thenReturn(1);

            scheduler.poll();

            ArgumentCaptor<FileDispatchReceiptPollAckParam> acknowledged =
                    ArgumentCaptor.forClass(FileDispatchReceiptPollAckParam.class);
            verify(fileDispatchRepository).markReceiptPollAcked(acknowledged.capture());
            assertThat(acknowledged.getValue()).satisfies(ack -> {
                assertThat(ack.tenantId()).isEqualTo("tenant-1");
                assertThat(ack.fileId()).isEqualTo(42L);
                assertThat(ack.channelCode()).isEqualTo("channel-1");
                assertThat(ack.externalRequestId()).isEqualTo("req-1");
                assertThat(ack.dispatchAttempt()).isEqualTo(1);
                assertThat(ack.claimToken()).isNotBlank();
                assertThat(ack.receiptCode()).isEqualTo("receipt-1");
            });
            verify(fileRecords).updateFileStatus(eq(42L), eq("DISPATCHED"), any());
        } finally {
            scheduler.shutdown();
            server.stop(0);
        }
    }

    private void stubClaim(List<PendingReceiptPollRow> rows) {
        if (rows.isEmpty()) {
            when(fileDispatchRepository.selectReceiptPollCandidateIds(anyInt(), anyLong()))
                    .thenReturn(List.of());
            return;
        }
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            ids.add((long) (i + 1));
        }
        when(fileDispatchRepository.selectReceiptPollCandidateIds(anyInt(), anyLong()))
                .thenReturn(ids)
                .thenReturn(List.of());
        when(fileDispatchRepository.claimReceiptPollByIds(any())).thenReturn(rows);
    }

    private static final class NoopTransactionManager implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {}

        @Override
        public void rollback(TransactionStatus status) {}
    }

    private static Stream<Arguments> acknowledgedResponses() {
        return Stream.of(
                Arguments.of("acknowledged", "{\"acknowledged\":true,\"receiptCode\":\"receipt-1\"}"),
                Arguments.of("status", "{\"status\":\"ACKED\",\"receiptCode\":\"receipt-1\"}"),
                Arguments.of("receipt_status", "{\"receipt_status\":\"SUCCESS\",\"receiptCode\":\"receipt-1\"}"));
    }

    @Test
    @DisplayName("连接拒绝、套接字超时、域名解析失败与包装异常判为瞬时连通性失败,业务异常与普通读写异常不判")
    void isTransientConnectivityFailure_classifiesNetExceptions() {
        // 直/嵌套 connect-refused / 超时 / DNS 都算瞬时连通性失败 (仅 message 日志, 不打 stack)。
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(new ConnectException()))
                .isTrue();
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(new SocketTimeoutException()))
                .isTrue();
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(new UnknownHostException()))
                .isTrue();
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(
                        new RuntimeException("wrap", new ConnectException("refused"))))
                .isTrue();
        // 非连通性 — 业务异常应保留 stack
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(
                        new IllegalStateException("bad payload")))
                .isFalse();
        assertThat(DispatchReceiptPollScheduler.isTransientConnectivityFailure(new IOException("io")))
                .isFalse();
    }
}
