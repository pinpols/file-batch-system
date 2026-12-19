package io.github.pinpols.batch.worker.dispatchs.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;
import io.github.pinpols.batch.testing.OrchestratorWireMockSupport;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.dispatchs.BatchWorkerDispatchApplication;
import io.github.pinpols.batch.worker.dispatchs.config.DispatchReceiptPollProperties;
import io.github.pinpols.batch.worker.dispatchs.domain.DispatchJobContext;
import io.github.pinpols.batch.worker.dispatchs.domain.DispatchPayload;
import io.github.pinpols.batch.worker.dispatchs.domain.DispatchStageResult;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.channel.DispatchResult;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollAckParam;
import io.github.pinpols.batch.worker.dispatchs.stage.AckDispatchStep;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@SpringBootTest(
        classes = BatchWorkerDispatchApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "batch.worker.dispatch.receipt-poll.enabled=false")
@DisplayName("异步分发回执：本地 HTTP 确认后持久化推进文件状态")
class DispatchReceiptPollIntegrationTest extends AbstractIntegrationTest {

    @DynamicPropertySource
    static void orchestratorStub(DynamicPropertyRegistry registry) {
        OrchestratorWireMockSupport.registerOrchestratorBaseUrls(registry);
    }

    private final FileDispatchRepository dispatchRepository;
    private final PlatformFileRecordRepository fileRecords;
    private final AckDispatchStep ackStep;
    private final PlatformTransactionManager transactionManager;
    private final MeterRegistry meterRegistry;

    @Autowired
    DispatchReceiptPollIntegrationTest(
            FileDispatchRepository dispatchRepository,
            PlatformFileRecordRepository fileRecords,
            AckDispatchStep ackStep,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager,
            MeterRegistry meterRegistry) {
        this.dispatchRepository = dispatchRepository;
        this.fileRecords = fileRecords;
        this.ackStep = ackStep;
        this.transactionManager = transactionManager;
        this.meterRegistry = meterRegistry;
    }

    @Test
    @DisplayName("带回执号的异步投递先保持待确认，下游确认后才更新分发和文件状态")
    void shouldKeepPendingUntilReceiverAcknowledges() throws Exception {
        AtomicBoolean acknowledged = new AtomicBoolean(false);
        AtomicInteger receiptRequests = new AtomicInteger();
        AtomicReference<String> receivedQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/receipt", exchange -> {
            receiptRequests.incrementAndGet();
            receivedQuery.set(exchange.getRequestURI().getRawQuery());
            byte[] body = ("{\"acknowledged\":" + acknowledged.get() + ",\"receiptCode\":\"receipt-final\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var response = exchange.getResponseBody()) {
                response.write(body);
            }
        });
        server.start();
        DispatchReceiptPollProperties properties = new DispatchReceiptPollProperties();
        // 本用例连续两轮立即轮询，不需要退避等待：零退避让未确认记录在下一轮立即可再领。
        properties.setBackoffBaseSeconds(0);
        BatchSecurityProperties security = new BatchSecurityProperties();
        security.setBypassMode(true);
        DispatchReceiptPollScheduler scheduler = new DispatchReceiptPollScheduler(
                properties,
                dispatchRepository,
                new ObjectMapper(),
                fileRecords,
                new SimpleMeterRegistry(),
                security,
                transactionManager);
        scheduler.initializeMeters();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(
                    new DriverManagerDataSource(platformJdbcUrl(), platformJdbcUsername(), platformJdbcPassword()));
            String suffix = UUID.randomUUID().toString();
            String tenantId = "receipt-" + suffix;
            String channelCode = "async-" + suffix;
            String requestId = "request-" + suffix;
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/receipt";
            Long fileId = seedPendingDispatch(jdbc, tenantId, channelCode, requestId, endpoint, suffix);
            DispatchPayload payload =
                    new DispatchPayload(fileId.toString(), null, channelCode, null, null, null, null, null, null, null);
            DispatchJobContext context = new DispatchJobContext();
            context.setTenantId(tenantId);
            context.getAttributes().put(PipelineRuntimeKeys.FILE_ID, fileId);
            context.getAttributes().put(DispatchRuntimeKeys.DISPATCH_PAYLOAD, payload);
            context.getAttributes()
                    .put(
                            DispatchRuntimeKeys.DISPATCH_RESULT,
                            new DispatchResult(true, requestId, "receipt-initial", false, true, "ok", null));

            DispatchStageResult result = ackStep.execute(context);
            assertThat(result.success()).isTrue();
            String selectDispatchSql = """
          select dispatch_status, receipt_status, receipt_code
          from batch.file_dispatch_record where tenant_id = ? and file_id = ? and channel_code = ?
          """;
            String selectFileStatusSql = "select file_status from batch.file_record where id = ?";
            Map<String, Object> beforePoll = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(beforePoll).containsEntry("dispatch_status", "SENT").containsEntry("receipt_status", "PENDING");
            scheduler.poll();
            assertThat(receiptRequests).hasValue(1);
            assertThat(receivedQuery).hasValue("externalRequestId=" + requestId);
            Map<String, Object> beforeConfirmation = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(beforeConfirmation)
                    .containsEntry("dispatch_status", "SENT")
                    .containsEntry("receipt_status", "PENDING");
            String beforeFileStatus = jdbc.queryForObject(selectFileStatusSql, String.class, fileId);
            assertThat(beforeFileStatus).isEqualTo("DISPATCHING");

            acknowledged.set(true);
            scheduler.poll();
            assertThat(receiptRequests).hasValue(2);
            Map<String, Object> afterConfirmation = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(afterConfirmation)
                    .containsEntry("dispatch_status", "ACKED")
                    .containsEntry("receipt_status", "SUCCESS")
                    .containsEntry("receipt_code", "receipt-final");
            String afterFileStatus = jdbc.queryForObject(selectFileStatusSql, String.class, fileId);
            assertThat(afterFileStatus).isEqualTo("DISPATCHED");
        } finally {
            scheduler.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("回执确认后文件状态写入失败时整笔回滚,下一轮重新领取并收尾")
    void shouldRollbackAckAndRetry_whenFileStatusUpdateFails() throws Exception {
        AtomicInteger receiptRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/receipt", exchange -> {
            receiptRequests.incrementAndGet();
            byte[] body = "{\"acknowledged\":true,\"receiptCode\":\"receipt-final\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var response = exchange.getResponseBody()) {
                response.write(body);
            }
        });
        server.start();
        DispatchReceiptPollProperties properties = new DispatchReceiptPollProperties();
        properties.setBackoffBaseSeconds(0);
        BatchSecurityProperties security = new BatchSecurityProperties();
        security.setBypassMode(true);
        DispatchReceiptPollScheduler scheduler = new DispatchReceiptPollScheduler(
                properties,
                dispatchRepository,
                new ObjectMapper(),
                fileRecords,
                new SimpleMeterRegistry(),
                security,
                transactionManager);
        scheduler.initializeMeters();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(
                    new DriverManagerDataSource(platformJdbcUrl(), platformJdbcUsername(), platformJdbcPassword()));
            String suffix = UUID.randomUUID().toString();
            String tenantId = "receipt-retry-" + suffix;
            String channelCode = "async-retry-" + suffix;
            String requestId = "request-retry-" + suffix;
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/receipt";
            Long fileId = seedPendingDispatch(jdbc, tenantId, channelCode, requestId, endpoint, suffix);
            double acknowledgedBefore = acknowledgedReceiptCount();
            // 构造非法文件状态迁移（ARCHIVED → DISPATCHED 不允许），让 ACK 后的文件更新抛出业务异常。
            final String markFileArchivedSql = "update batch.file_record set file_status = 'ARCHIVED' where id = ?";
            jdbc.update(markFileArchivedSql, fileId);

            // 第一次：ACK 写入成功但文件状态更新抛错，事务回滚后分发记录仍是待确认。
            scheduler.poll();
            assertThat(receiptRequests).hasValue(1);
            assertThat(dispatchStatus(jdbc, tenantId, fileId, channelCode)).isEqualTo("SENT");
            assertThat(fileStatus(jdbc, fileId)).isEqualTo("ARCHIVED");
            assertThat(acknowledgedReceiptCount()).isEqualTo(acknowledgedBefore);

            // 修正文件状态后重试：重新领取并同时完成 ACK 与文件状态推进。
            final String restoreFileDispatchingSql =
                    "update batch.file_record set file_status = 'DISPATCHING' where id = ?";
            jdbc.update(restoreFileDispatchingSql, fileId);
            scheduler.poll();
            assertThat(receiptRequests).hasValue(2);
            assertThat(dispatchStatus(jdbc, tenantId, fileId, channelCode)).isEqualTo("ACKED");
            assertThat(fileStatus(jdbc, fileId)).isEqualTo("DISPATCHED");
            assertThat(acknowledgedReceiptCount()).isEqualTo(acknowledgedBefore + 1.0);
        } finally {
            scheduler.shutdown();
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A20 真实 PG 验收: 跨日待回执保持 PENDING，重发后旧 attempt 迟到回执被数据库严格隔离返回 0 行")
    void shouldIsolateCrossDayPendingAndStaleAttemptLateReceiptInPostgres() throws Exception {
        AtomicBoolean attempt2Acked = new AtomicBoolean(false);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/receipt", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            boolean ack = query != null && query.contains("attempt-2") && attempt2Acked.get();
            byte[] body = ("{\"acknowledged\":" + ack + ",\"receiptCode\":\"rcp-attempt-2\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream response = exchange.getResponseBody()) {
                response.write(body);
            }
        });
        server.start();
        DispatchReceiptPollProperties properties = new DispatchReceiptPollProperties();
        properties.setBackoffBaseSeconds(0);
        BatchSecurityProperties security = new BatchSecurityProperties();
        security.setBypassMode(true);
        DispatchReceiptPollScheduler scheduler = new DispatchReceiptPollScheduler(
                properties,
                dispatchRepository,
                new ObjectMapper(),
                fileRecords,
                new SimpleMeterRegistry(),
                security,
                transactionManager);
        scheduler.initializeMeters();
        try {
            JdbcTemplate jdbc = new JdbcTemplate(
                    new DriverManagerDataSource(platformJdbcUrl(), platformJdbcUsername(), platformJdbcPassword()));
            String suffix = UUID.randomUUID().toString();
            String tenantId = "a20-" + suffix;
            String channelCode = "ch-" + suffix;
            String staleRequestId = "req-attempt-1-" + suffix;
            String latestRequestId = "req-attempt-2-" + suffix;
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/receipt";

            Long fileId = seedPendingDispatch(jdbc, tenantId, channelCode, staleRequestId, endpoint, suffix);
            // 模拟跨日（25 小时前）发出并经历重发升级为 attempt=2 + 独立 external_request_id
            String upgradeAttemptSql = """
                    update batch.file_dispatch_record
                    set dispatch_attempt = 2,
                        external_request_id = ?,
                        dispatched_at = now() - interval '25 hours'
                    where tenant_id = ? and file_id = ? and channel_code = ?
                    """;
            jdbc.update(upgradeAttemptSql, latestRequestId, tenantId, fileId, channelCode);

            // 1. 跨日对端仍未确认 → 真实数据库保持 SENT + PENDING，文件保持 DISPATCHING
            scheduler.poll();
            String selectDispatchSql = """
                    select dispatch_status, receipt_status, receipt_code, external_request_id, dispatch_attempt
                    from batch.file_dispatch_record where tenant_id = ? and file_id = ? and channel_code = ?
                    """;
            Map<String, Object> crossDayPending = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(crossDayPending)
                    .containsEntry("dispatch_status", "SENT")
                    .containsEntry("receipt_status", "PENDING")
                    .containsEntry("external_request_id", latestRequestId)
                    .containsEntry("dispatch_attempt", 2);
            assertThat(fileStatus(jdbc, fileId)).isEqualTo("DISPATCHING");

            // 2. 旧 attempt=1 的迟到回执直接尝试写库 → PostgreSQL 按 (external_request_id, dispatch_attempt) 严格拦截返回 0 行
            int staleRows = dispatchRepository.markReceiptPollAcked(FileDispatchReceiptPollAckParam.builder()
                    .tenantId(tenantId)
                    .fileId(fileId)
                    .channelCode(channelCode)
                    .externalRequestId(staleRequestId)
                    .dispatchAttempt(1)
                    .claimToken("stale-claim")
                    .receiptCode("rcp-stale-1")
                    .dispatchStatus("ACKED")
                    .receiptStatus("SUCCESS")
                    .build());
            assertThat(staleRows).isZero();
            Map<String, Object> afterStale = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(afterStale).containsEntry("dispatch_status", "SENT").containsEntry("receipt_status", "PENDING");

            // 3. 最新 attempt=2 对端确认后，真实轮询推进数据库至 ACKED + SUCCESS + DISPATCHED
            attempt2Acked.set(true);
            scheduler.poll();
            Map<String, Object> afterLatestAck = jdbc.queryForMap(selectDispatchSql, tenantId, fileId, channelCode);
            assertThat(afterLatestAck)
                    .containsEntry("dispatch_status", "ACKED")
                    .containsEntry("receipt_status", "SUCCESS")
                    .containsEntry("receipt_code", "rcp-attempt-2")
                    .containsEntry("dispatch_attempt", 2);
            assertThat(fileStatus(jdbc, fileId)).isEqualTo("DISPATCHED");
        } finally {
            scheduler.shutdown();
            server.stop(0);
        }
    }

    private Long seedPendingDispatch(
            JdbcTemplate jdbc, String tenantId, String channelCode, String requestId, String endpoint, String suffix) {
        final String insertChannelSql = """
          insert into batch.file_channel_config (
            tenant_id, channel_code, channel_name, channel_type, target_endpoint, auth_type,
            config_json, receipt_policy, timeout_seconds, enabled, is_deleted
          ) values (?, ?, '异步回执测试', 'API', ?, 'NONE',
            jsonb_build_object('receipt_poll_url', ?), 'POLLING', 30, true, false)
          """;
        jdbc.update(insertChannelSql, tenantId, channelCode, endpoint, endpoint);
        final String insertFileSql = """
          insert into batch.file_record (
            tenant_id, file_code, biz_type, file_category, file_name, file_format_type,
            file_size_bytes, checksum_type, storage_type, storage_path, source_type, file_status
          ) values (?, ?, 'OUTPUT', 'OUTPUT', 'receipt.json', 'JSON', 1, 'NONE',
            'LOCAL', ?, 'SYSTEM', 'DISPATCHING') returning id
          """;
        Long fileId = jdbc.queryForObject(insertFileSql, Long.class, tenantId, suffix, "/" + suffix);
        final String insertDispatchSql = """
          insert into batch.file_dispatch_record (
            tenant_id, file_id, channel_code, dispatch_status, receipt_code, receipt_status,
            external_request_id, dispatched_at
          ) values (?, ?, ?, 'SENT', 'receipt-initial', 'PENDING', ?, now())
          """;
        jdbc.update(insertDispatchSql, tenantId, fileId, channelCode, requestId);
        return fileId;
    }

    private String dispatchStatus(JdbcTemplate jdbc, String tenantId, Long fileId, String channelCode) {
        final String selectDispatchStatusSql = """
          select dispatch_status from batch.file_dispatch_record
          where tenant_id = ? and file_id = ? and channel_code = ?
          """;
        return jdbc.queryForObject(selectDispatchStatusSql, String.class, tenantId, fileId, channelCode);
    }

    private double acknowledgedReceiptCount() {
        return meterRegistry.get("dispatch.receipt.total").counter().count();
    }

    private String fileStatus(JdbcTemplate jdbc, Long fileId) {
        return jdbc.queryForObject("select file_status from batch.file_record where id = ?", String.class, fileId);
    }
}
