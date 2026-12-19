package io.github.pinpols.batch.orchestrator.application.service.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Map;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.dto.LaunchResponse;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.kafka.BatchKafkaTopicNamespace;
import io.github.pinpols.batch.common.kafka.BatchTopics;
import io.github.pinpols.batch.orchestrator.application.error.OperationFailure;
import io.github.pinpols.batch.orchestrator.application.error.OperationFailure.Kind;
import io.github.pinpols.batch.orchestrator.application.ratelimit.RateLimitAction;
import io.github.pinpols.batch.orchestrator.application.ratelimit.TenantActionRateLimiter;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunLaunchService;
import io.github.pinpols.batch.orchestrator.config.TriggerConsumerProperties;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.infrastructure.trigger.TriggerLaunchConsumer;
import io.github.pinpols.batch.orchestrator.service.LaunchService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 守护 launch 入口的租户级限流:
 *
 * <ul>
 *   <li>tryConsume 失败 → 抛 429,不调底层 LaunchService
 *   <li>tryConsume 通过 → 透传到 LaunchService
 *   <li>可信 Kafka 队列入口 → 跳过 HTTP 防盗刷限流并透传
 * </ul>
 */
@DisplayName("启动应用服务: 租户级限流的拦截与透传口径")
@ExtendWith(MockitoExtension.class)
class LaunchApplicationServiceTest {

    @Mock
    private LaunchService launchService;

    @Mock
    private TenantActionRateLimiter rateLimiter;

    @Mock
    private WorkflowRunLaunchService workflowRunLaunchService;

    @Mock
    private OrchestratorGracefulShutdown gracefulShutdown;

    @Mock
    private Acknowledgment acknowledgment;

    private LaunchApplicationService service;

    @BeforeEach
    void setUp() {
        service = new LaunchApplicationService(rateLimiter, workflowRunLaunchService);
    }

    private LaunchRequest request(String tenantId) {
        return LaunchRequest.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(71L)
                .bizDate(LocalDate.now())
                .triggerType(TriggerType.SCHEDULED)
                .requestId("req")
                .traceId("trace")
                .params(Map.of())
                .build();
    }

    @Test
    @DisplayName("限流失败 → 抛 429,LaunchService 不被调用")
    void shouldThrowRateLimited_whenPermitDenied() {
        LaunchRequest req = request("ta");
        when(rateLimiter.tryConsume("ta", RateLimitAction.LAUNCH)).thenReturn(false);

        assertThatThrownBy(() -> service.launch(req))
                .isInstanceOf(OperationFailure.class)
                .extracting(error -> ((OperationFailure) error).kind())
                .isEqualTo(Kind.RATE_LIMITED);

        verify(launchService, never()).launch(any());
    }

    @Test
    @DisplayName("限流通过 → 透传到根 Workflow Launch 服务,返回其结果")
    void shouldDelegateToLaunchService_whenPermitGranted() {
        LaunchRequest req = request("ta");
        LaunchResponse expected = new LaunchResponse("inst-001", "trace");
        when(rateLimiter.tryConsume("ta", RateLimitAction.LAUNCH)).thenReturn(true);
        when(workflowRunLaunchService.launch(req)).thenReturn(expected);

        LaunchResponse result = service.launch(req);
        assertThat(result).isSameAs(expected);
    }

    @Test
    @DisplayName("可信队列入口 → 不重复执行 HTTP 限流,直接透传到 LaunchService")
    void shouldSkipRateLimit_whenLaunchingFromTrustedQueue() {
        LaunchRequest req = request("ta");
        LaunchResponse expected = new LaunchResponse("inst-queue", "trace-queue");
        when(workflowRunLaunchService.launch(req)).thenReturn(expected);

        LaunchResponse result = service.launchFromTrustedQueue(req);

        assertThat(result).isSameAs(expected);
        verify(rateLimiter, never()).tryConsume(anyString(), any());
        verify(workflowRunLaunchService).launch(req);
        verify(launchService, never()).launch(any());
    }

    @Test
    @DisplayName("旧版 Job 根启动消息只确认并拒绝，不回退创建 JobInstance")
    void shouldDropLegacyJobRootMessageFromTrustedQueue() {
        when(gracefulShutdown.isDraining()).thenReturn(false);
        when(gracefulShutdown.tryEnterLaunch()).thenReturn(true);
        TriggerLaunchConsumer consumer = new TriggerLaunchConsumer(
                service,
                gracefulShutdown,
                new SimpleMeterRegistry(),
                new TriggerConsumerProperties(),
                new BatchKafkaTopicNamespace(""));
        String legacyEnvelope = """
        {
          "launchRequest": {
            "tenantId": "ta",
            "jobCode": "LEGACY_JOB_ROOT",
            "bizDate": "2026-10-21",
            "triggerType": "MANUAL",
            "requestId": "legacy-job-root-request",
            "traceId": "legacy-job-root-trace",
            "params": {}
          },
          "dedupKey": "ta:LEGACY_JOB_ROOT:2026-10-21",
          "sourceFireTime": "2026-10-21T00:00:00Z",
          "envelopeVersion": 2
        }
        """;
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>(BatchTopics.TRIGGER_LAUNCH_V1, 0, 0L, "legacy-job-root-request", legacyEnvelope);

        consumer.consume(record, acknowledgment);

        verify(acknowledgment).acknowledge();
        verify(launchService, never()).launch(any());
        verify(workflowRunLaunchService, never()).launch(any());
    }

    @Test
    @DisplayName("HTTP 入口拒绝 Job-only 根启动")
    void shouldRejectJobOnlyTopLevelLaunch() {
        LaunchRequest jobTarget =
                new LaunchRequest("ta", "j", LocalDate.now(), TriggerType.API, "req-job", "trace-job", Map.of());

        assertThatThrownBy(() -> service.launch(jobTarget))
                .isInstanceOf(OperationFailure.class)
                .extracting(error -> ((OperationFailure) error).kind())
                .isEqualTo(Kind.INVALID_INPUT);

        verify(rateLimiter, never()).tryConsume(anyString(), any());
        verify(launchService, never()).launch(any());
        verify(workflowRunLaunchService, never()).launch(any());
    }

    @Test
    @DisplayName("Workflow ID 目标进入唯一根 Workflow Launch 服务，不伪装成 Job Launch")
    void shouldRouteWorkflowTargetToRootWorkflowLauncher() {
        LaunchRequest req = LaunchRequest.builder()
                .tenantId("ta")
                .workflowDefinitionId(71L)
                .bizDate(LocalDate.now())
                .triggerType(TriggerType.API)
                .requestId("req-wf")
                .traceId("trace-wf")
                .params(Map.of())
                .build();
        LaunchResponse expected = new LaunchResponse("workflow-71", "trace-wf");
        when(rateLimiter.tryConsume("ta", RateLimitAction.LAUNCH)).thenReturn(true);
        when(workflowRunLaunchService.launch(req)).thenReturn(expected);

        assertThat(service.launch(req)).isSameAs(expected);
        verify(workflowRunLaunchService).launch(req);
        verify(launchService, never()).launch(any());
    }

    @Test
    @DisplayName("限流 key 使用 request.tenantId(不漂移到其他租户)")
    void shouldUseRequestTenant_whenRateLimiting() {
        LaunchRequest req = request("tenant-X");
        when(rateLimiter.tryConsume("tenant-X", RateLimitAction.LAUNCH)).thenReturn(false);

        assertThatThrownBy(() -> service.launch(req)).isInstanceOf(OperationFailure.class);
        verify(rateLimiter).tryConsume("tenant-X", RateLimitAction.LAUNCH);
    }
}
