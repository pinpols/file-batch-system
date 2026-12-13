package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceFact;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.FactAvailability;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobStepInstanceResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.DiagnosisSummary;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.Finding;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.InstanceSummary;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.OutboxStatusCount;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse.StatusCount;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

@DisplayName("诊断事实采集器测试: 角色字段裁剪、缺测不填零、已知零值保留与异常隔离")
class DefaultDiagnosisFactCollectorTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("管理员权限采数输出完整 15 项事实, 已知零值标 KNOWN, 未采集字段标 NOT_COLLECTED 且不填零")
    void shouldCollectAllFactsAndDistinguishZeroFromNotCollected_whenAdminScopeGranted() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("FAILED")
                .failureClass("DEPENDENCY")
                .dedupKey("tenant-a:SETTLE_DAILY:2026-12-12:file-111")
                .runAttempt(3)
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(instance);
        when(queryService.jobStepInstances(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        50,
                        List.of(ConsoleJobStepInstanceResponse.builder()
                                .id(10L)
                                .stepCode("LOAD_FILE")
                                .stepStatus("FAILED")
                                .retryCount(2)
                                .errorCode("ERR_FILE_MISSING")
                                .errorMessage("raw stacktrace should never leak")
                                .build())));
        when(queryService.jobInstances(any())).thenReturn(new PageResponse<>(1L, 1, 20, List.of(instance)));
        when(clusterService.instanceDiagnosis("tenant-a", 1001L))
                .thenReturn(new ConsoleInstanceDiagnosisResponse(
                        "tenant-a",
                        1001L,
                        false,
                        InstanceSummary.builder()
                                .id(1001L)
                                .instanceStatus("FAILED")
                                .build(),
                        new DiagnosisSummary(
                                List.of(),
                                List.of(new StatusCount("READY", 4L), new StatusCount("FAILED", 1L)),
                                List.of(
                                        new OutboxStatusCount("NEW", 2L, NOW, NOW),
                                        new OutboxStatusCount("FAILED", 1L, NOW, NOW)),
                                0L),
                        List.of(new Finding(
                                "WARN",
                                "RUNNING_TASK_HEARTBEAT_STALE",
                                "raw message",
                                List.of(),
                                Map.of("secret", "do-not-expose")))));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK);

        DiagnosisFactCollectionResult result = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.ADMIN)),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE, DiagnosisFieldScopes.CLUSTER_DEEP));

        Map<String, EvidenceFact> byCode = indexByCode(result.facts());
        assertThat(byCode).hasSize(15);
        assertThat(result.snapshotRef()).startsWith("S-").doesNotContain("1001");
        assertThat(result.attemptConflict()).isFalse();
        assertFact(byCode, DiagnosisFactCodes.INSTANCE_STATUS, FactAvailability.KNOWN, "FAILED");
        assertFact(byCode, DiagnosisFactCodes.CURRENT_ATTEMPT_NO, FactAvailability.KNOWN, "3");
        assertFact(byCode, DiagnosisFactCodes.FAILURE_CLASS, FactAvailability.KNOWN, "DEPENDENCY");
        assertFact(byCode, DiagnosisFactCodes.ERROR_CODE, FactAvailability.KNOWN, "ERR_FILE_MISSING");
        assertFact(byCode, DiagnosisFactCodes.FAILED_STEP_CODE, FactAvailability.KNOWN, "LOAD_FILE");
        assertFact(byCode, DiagnosisFactCodes.HAS_NEWER_ATTEMPT, FactAvailability.KNOWN, "false");
        assertFact(byCode, DiagnosisFactCodes.READY_TASK_COUNT, FactAvailability.KNOWN, "4");
        assertFact(byCode, DiagnosisFactCodes.RUNNING_TASK_COUNT, FactAvailability.KNOWN, "0");
        assertFact(byCode, DiagnosisFactCodes.FAILED_TASK_COUNT, FactAvailability.KNOWN, "1");
        // RUNNING_TASK_HEARTBEAT_STALE 等 Worker 异常不得误计为权威租约过期数
        assertFact(byCode, DiagnosisFactCodes.EXPIRED_LEASE_COUNT, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.OUTBOX_PENDING_COUNT, FactAvailability.KNOWN, "2");
        assertFact(byCode, DiagnosisFactCodes.OUTBOX_FAILED_COUNT, FactAvailability.KNOWN, "1");
        assertFact(byCode, DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS, FactAvailability.KNOWN, "0");
        assertFact(
                byCode, DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.UPSTREAM_UNMET_COUNT, FactAvailability.NOT_COLLECTED, null);
    }

    @Test
    @DisplayName("非管理员无 CLUSTER_DEEP 权限时不调用集群诊断服务, 深度字段显式标 UNAUTHORIZED 且值为 null")
    void shouldSkipClusterServiceAndMarkDeepFactsUnauthorized_whenClusterScopeMissing() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("RUNNING")
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(instance);
        when(queryService.jobStepInstances(any())).thenReturn(new PageResponse<>(0L, 1, 50, List.of()));
        when(queryService.jobInstances(any())).thenReturn(new PageResponse<>(1L, 1, 20, List.of(instance)));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK);

        DiagnosisFactCollectionResult result = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.AUDITOR)), Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));

        verifyNoInteractions(clusterService);
        Map<String, EvidenceFact> byCode = indexByCode(result.facts());
        assertFact(byCode, DiagnosisFactCodes.INSTANCE_STATUS, FactAvailability.KNOWN, "RUNNING");
        assertFact(byCode, DiagnosisFactCodes.CURRENT_ATTEMPT_NO, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.READY_TASK_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.RUNNING_TASK_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.FAILED_TASK_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.EXPIRED_LEASE_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.OUTBOX_PENDING_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.OUTBOX_FAILED_COUNT, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS, FactAvailability.UNAUTHORIZED, null);
        assertFact(byCode, DiagnosisFactCodes.SHARED_POOL_FALLBACK_ONLINE_WORKERS, FactAvailability.UNAUTHORIZED, null);
    }

    @Test
    @DisplayName("集群诊断缺测或抛出异常时不填零且不透传异常栈, 同业务日出现新实例时标记尝试冲突")
    void shouldNeverFillZeroOnMissingOrFailedClusterQueryAndDetectAttemptConflict() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse oldAttempt = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .instanceStatus("FAILED")
                .build();
        ConsoleJobInstanceResponse newerAttempt = ConsoleJobInstanceResponse.builder()
                .id(1002L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .parentInstanceId(1001L)
                .instanceStatus("RUNNING")
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(oldAttempt);
        when(queryService.jobStepInstances(any())).thenThrow(new IllegalStateException("db timeout"));
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(2L, 1, 20, List.of(oldAttempt, newerAttempt)));
        when(clusterService.instanceDiagnosis("tenant-a", 1001L))
                .thenThrow(new IllegalStateException("cluster query timeout"));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK);

        DiagnosisFactCollectionResult result = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.ADMIN)),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE, DiagnosisFieldScopes.CLUSTER_DEEP));

        Map<String, EvidenceFact> byCode = indexByCode(result.facts());
        assertThat(result.attemptConflict()).isTrue();
        assertFact(byCode, DiagnosisFactCodes.HAS_NEWER_ATTEMPT, FactAvailability.KNOWN, "true");
        assertFact(byCode, DiagnosisFactCodes.CURRENT_ATTEMPT_NO, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.READY_TASK_COUNT, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.TARGET_GROUP_ONLINE_WORKERS, FactAvailability.NOT_COLLECTED, null);
        assertFact(byCode, DiagnosisFactCodes.OUTBOX_PENDING_COUNT, FactAvailability.NOT_COLLECTED, null);
    }

    @Test
    @DisplayName("同业务日不同业务幂等键的独立实例不被误判为更新重跑尝试，同幂等键更高 runAttempt 才标冲突")
    void shouldNotTreatIndependentSameDayPeerAsNewerAttemptAndShouldUseDedupKeyAndRunAttempt() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse file111 = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .relatedFileId(111L)
                .dedupKey("tenant-a:SETTLE_DAILY:file-111")
                .runAttempt(1)
                .instanceStatus("FAILED")
                .failureClass("CONFIG")
                .build();
        ConsoleJobInstanceResponse independentFile222 = ConsoleJobInstanceResponse.builder()
                .id(1002L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .relatedFileId(222L)
                .dedupKey("tenant-a:SETTLE_DAILY:file-222")
                .runAttempt(1)
                .instanceStatus("SUCCESS")
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(file111);
        when(queryService.jobStepInstances(any())).thenReturn(new PageResponse<>(0L, 1, 50, List.of()));
        when(queryService.hasNewerAttempt("tenant-a", 1001L, "tenant-a:SETTLE_DAILY:file-111", 1))
                .thenReturn(Optional.empty());
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(2L, 1, 20, List.of(file111, independentFile222)));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK);

        DiagnosisFactCollectionResult independentResult = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.AUDITOR)), Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(independentResult.attemptConflict()).isFalse();
        assertFact(
                indexByCode(independentResult.facts()),
                DiagnosisFactCodes.HAS_NEWER_ATTEMPT,
                FactAvailability.KNOWN,
                "false");

        // 同 dedupKey 且 runAttempt 更大时才确认存在更新重跑尝试
        ConsoleJobInstanceResponse realRerun = ConsoleJobInstanceResponse.builder()
                .id(1003L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .relatedFileId(111L)
                .dedupKey("tenant-a:SETTLE_DAILY:file-111")
                .runAttempt(2)
                .instanceStatus("RUNNING")
                .build();
        when(queryService.jobInstances(any()))
                .thenReturn(new PageResponse<>(3L, 1, 20, List.of(file111, independentFile222, realRerun)));

        DiagnosisFactCollectionResult rerunResult = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.AUDITOR)), Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(rerunResult.attemptConflict()).isTrue();
        assertFact(
                indexByCode(rerunResult.facts()), DiagnosisFactCodes.HAS_NEWER_ATTEMPT, FactAvailability.KNOWN, "true");
    }

    @Test
    @DisplayName("已成功步骤的局部重试次数不跨层推导为作业整体运行次数 CURRENT_ATTEMPT_NO")
    void shouldUseJobInstanceRunAttemptRatherThanStepRetryCountForCurrentAttemptNo() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        ConsoleClusterDiagnosticService clusterService = mock(ConsoleClusterDiagnosticService.class);

        ConsoleJobInstanceResponse instance = ConsoleJobInstanceResponse.builder()
                .id(1001L)
                .tenantId("tenant-a")
                .jobCode("SETTLE_DAILY")
                .bizDate(LocalDate.of(2026, 12, 12))
                .dedupKey("tenant-a:SETTLE_DAILY:file-111")
                .runAttempt(1)
                .instanceStatus("FAILED")
                .build();
        when(queryService.jobInstance("tenant-a", 1001L)).thenReturn(instance);
        when(queryService.hasNewerAttempt("tenant-a", 1001L, "tenant-a:SETTLE_DAILY:file-111", 1))
                .thenReturn(Optional.of(Boolean.FALSE));
        when(queryService.jobStepInstances(any()))
                .thenReturn(new PageResponse<>(
                        2L,
                        1,
                        50,
                        List.of(
                                ConsoleJobStepInstanceResponse.builder()
                                        .id(10L)
                                        .stepCode("STEP_A")
                                        .stepStatus("SUCCESS")
                                        .retryCount(2)
                                        .build(),
                                ConsoleJobStepInstanceResponse.builder()
                                        .id(11L)
                                        .stepCode("STEP_B")
                                        .stepStatus("FAILED")
                                        .retryCount(0)
                                        .errorCode("ERR_SCHEMA")
                                        .build())));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), providerOf(clusterService), FIXED_CLOCK);

        DiagnosisFactCollectionResult result = collector.collect(
                sampleRequest(Set.of(ConsoleRoles.AUDITOR)), Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        Map<String, EvidenceFact> byCode = indexByCode(result.facts());
        assertFact(byCode, DiagnosisFactCodes.CURRENT_ATTEMPT_NO, FactAvailability.KNOWN, "1");
        assertFact(byCode, DiagnosisFactCodes.FAILED_STEP_CODE, FactAvailability.KNOWN, "STEP_B");
        assertFact(byCode, DiagnosisFactCodes.ERROR_CODE, FactAvailability.KNOWN, "ERR_SCHEMA");
    }

    private static DiagnosisRequest sampleRequest(Set<String> roles) {
        return new DiagnosisRequest(
                "tenant-a", "user-1", roles, DiagnosisScenario.JOB_STUCK, DiagnosisTargetType.JOB_INSTANCE, 1001L, NOW);
    }

    private static Map<String, EvidenceFact> indexByCode(List<EvidenceFact> facts) {
        return facts.stream().collect(Collectors.toMap(EvidenceFact::code, Function.identity()));
    }

    private static void assertFact(
            Map<String, EvidenceFact> byCode, String code, FactAvailability expectedAvailability, String expectedVal) {
        EvidenceFact fact = byCode.get(code);
        assertThat(fact).as("fact code=%s", code).isNotNull();
        assertThat(fact.availability()).as("availability for %s", code).isEqualTo(expectedAvailability);
        assertThat(fact.value()).as("value for %s", code).isEqualTo(expectedVal);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }
}
