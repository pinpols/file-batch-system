package io.github.pinpols.batch.worker.dispatchs.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.enums.FileReceiptStatus;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchReceiptPollProperties;
import io.github.pinpols.batch.worker.dispatchs.domain.PendingReceiptPollRow;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollAckParam;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollDeferParam;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * A20 真实生产类验收：直接驱动 {@link DispatchReceiptPollScheduler} + 本地 HTTP 回执服务端，
 * 验证跨日待回执不误签收、重发按 (externalRequestId, dispatchAttempt) 严格隔离，以及旧 attempt 回写返回 0 行时不误计入已签收。
 */
@DisplayName("A20 生产验收: DispatchReceiptPollScheduler 跨日待回执与重发 attempt 隔离")
class DispatchReceiptPollIsolationAcceptanceTest {

    private HttpServer receiptServer;
    private FileDispatchRepository fileDispatchRepository;
    private PlatformFileRecordRepository fileRecords;
    private DispatchReceiptPollScheduler scheduler;
    private String channelConfigJson;

    @BeforeEach
    void setUp() throws Exception {
        receiptServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiptServer.createContext("/receipt", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String body;
            if (query != null && query.contains("req-attempt-2")) {
                body = "{\"acknowledged\":true,\"receipt_status\":\"SUCCESS\",\"receiptCode\":\"RCP-ATTEMPT-2\"}";
            } else if (query != null && query.contains("req-stale-attempt-1")) {
                body = "{\"acknowledged\":true,\"receipt_status\":\"SUCCESS\",\"receiptCode\":\"RCP-STALE-1\"}";
            } else {
                body = "{\"acknowledged\":false,\"receipt_status\":\"PENDING\"}";
            }
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        receiptServer.start();
        int port = receiptServer.getAddress().getPort();
        channelConfigJson = "http://127.0.0.1:" + port + "/receipt";

        DispatchReceiptPollProperties properties = new DispatchReceiptPollProperties();
        properties.setEnabled(true);
        properties.setBatchSize(10);
        BatchSecurityProperties securityProperties = new BatchSecurityProperties();
        securityProperties.setBypassMode(true);

        fileDispatchRepository = mock(FileDispatchRepository.class);
        fileRecords = mock(PlatformFileRecordRepository.class);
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

    @AfterEach
    void tearDown() {
        if (receiptServer != null) {
            receiptServer.stop(0);
        }
    }

    @Test
    @DisplayName("跨日待回执：对端仍返回 PENDING 时只延后重轮询，绝不误标为已签收")
    void shouldDeferAndNotAck_whenCrossDayReceiptRemainsPending() {
        PendingReceiptPollRow pendingRow =
                new PendingReceiptPollRow("tenant-a", 7001L, "ch-bank", "req-cross-day-1", 1);
        when(fileDispatchRepository.selectReceiptPollCandidateIds(anyInt(), anyLong()))
                .thenReturn(List.of(101L));
        when(fileDispatchRepository.claimReceiptPollByIds(any())).thenReturn(List.of(pendingRow));
        when(fileDispatchRepository.loadChannel("tenant-a", "ch-bank"))
                .thenReturn(Map.of("receipt_poll_url", channelConfigJson));

        scheduler.poll();

        verify(fileDispatchRepository, never()).markReceiptPollAcked(any());
        verify(fileDispatchRepository, never()).recordAcknowledgedReceipt();
        ArgumentCaptor<FileDispatchReceiptPollDeferParam> deferCaptor =
                ArgumentCaptor.forClass(FileDispatchReceiptPollDeferParam.class);
        verify(fileDispatchRepository).deferReceiptPoll(deferCaptor.capture());
        assertThat(deferCaptor.getValue().externalRequestId()).isEqualTo("req-cross-day-1");
        assertThat(deferCaptor.getValue().dispatchAttempt()).isEqualTo(1);
    }

    @Test
    @DisplayName("重发隔离：同文件两代投递并行轮询时，仅按 (externalRequestId, dispatchAttempt) 精确确认最新代次")
    void shouldAckOnlyMatchingAttemptAndIsolateSupersededAttempt() {
        PendingReceiptPollRow attempt1Pending =
                new PendingReceiptPollRow("tenant-a", 7001L, "ch-bank", "req-attempt-1", 1);
        PendingReceiptPollRow attempt2Acked =
                new PendingReceiptPollRow("tenant-a", 7001L, "ch-bank", "req-attempt-2", 2);
        when(fileDispatchRepository.selectReceiptPollCandidateIds(anyInt(), anyLong()))
                .thenReturn(List.of(101L, 102L));
        when(fileDispatchRepository.claimReceiptPollByIds(any())).thenReturn(List.of(attempt1Pending, attempt2Acked));
        when(fileDispatchRepository.loadChannel("tenant-a", "ch-bank"))
                .thenReturn(Map.of("receipt_poll_url", channelConfigJson));
        when(fileDispatchRepository.markReceiptPollAcked(any())).thenReturn(1);

        scheduler.poll();

        ArgumentCaptor<FileDispatchReceiptPollAckParam> ackCaptor =
                ArgumentCaptor.forClass(FileDispatchReceiptPollAckParam.class);
        verify(fileDispatchRepository).markReceiptPollAcked(ackCaptor.capture());
        FileDispatchReceiptPollAckParam acked = ackCaptor.getValue();
        assertThat(acked.externalRequestId()).isEqualTo("req-attempt-2");
        assertThat(acked.dispatchAttempt()).isEqualTo(2);
        assertThat(acked.receiptCode()).isEqualTo("RCP-ATTEMPT-2");
        assertThat(acked.receiptStatus()).isEqualTo(FileReceiptStatus.SUCCESS.name());
        verify(fileDispatchRepository).recordAcknowledgedReceipt();

        ArgumentCaptor<FileDispatchReceiptPollDeferParam> deferCaptor =
                ArgumentCaptor.forClass(FileDispatchReceiptPollDeferParam.class);
        verify(fileDispatchRepository).deferReceiptPoll(deferCaptor.capture());
        assertThat(deferCaptor.getValue().externalRequestId()).isEqualTo("req-attempt-1");
        assertThat(deferCaptor.getValue().dispatchAttempt()).isEqualTo(1);
    }

    @Test
    @DisplayName("迟到旧回执被数据库乐观隔离（更新 0 行）时，不得误计入已签收指标或覆盖文件元数据")
    void shouldIgnoreLateReceiptWhenOptimisticUpdateReturnsZero() {
        PendingReceiptPollRow staleAttempt =
                new PendingReceiptPollRow("tenant-a", 7001L, "ch-bank", "req-stale-attempt-1", 1);
        when(fileDispatchRepository.selectReceiptPollCandidateIds(anyInt(), anyLong()))
                .thenReturn(List.of(101L));
        when(fileDispatchRepository.claimReceiptPollByIds(any())).thenReturn(List.of(staleAttempt));
        when(fileDispatchRepository.loadChannel("tenant-a", "ch-bank"))
                .thenReturn(Map.of("receipt_poll_url", channelConfigJson));
        // 模拟数据库按 (tenant_id, file_id, external_request_id, dispatch_attempt, claim_token) 拦截迟到旧回执返回 0 行
        when(fileDispatchRepository.markReceiptPollAcked(any())).thenReturn(0);

        scheduler.poll();

        verify(fileDispatchRepository).markReceiptPollAcked(any());
        verify(fileDispatchRepository, never()).recordAcknowledgedReceipt();
        verifyNoInteractions(fileRecords);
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
}
