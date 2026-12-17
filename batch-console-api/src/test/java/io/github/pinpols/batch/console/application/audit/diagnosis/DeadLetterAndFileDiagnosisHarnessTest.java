package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.console.application.contract.query.FileChainQueryRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisFactCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisTargetType;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.RedactedDiagnosisProjection;
import io.github.pinpols.batch.console.domain.audit.diagnosis.knowledge.BuiltInDiagnosisKnowledgeCatalog;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DefaultDiagnosisRuleEvaluator;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisCheckCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisFindingCodes;
import io.github.pinpols.batch.console.domain.audit.diagnosis.rule.DiagnosisProjectionBuilder;
import io.github.pinpols.batch.console.domain.audit.diagnosis.validator.DiagnosisRankingValidator;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordDetailResponse;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordResponse;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;

/** 验证死信任务（DEAD_LETTER）与文件/DQ（FILE_PIPELINE）确定性诊断 Harness 的授权、采数、规则、知识与外发脱敏闭环。 */
@DisplayName("死信与文件/DQ 诊断 Harness 测试: 授权隔离、采数规则、知识匹配与外发脱敏")
class DeadLetterAndFileDiagnosisHarnessTest {

    private static final Instant NOW = Instant.parse("2026-12-14T00:20:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    @DisplayName("死信 GIVE_UP 且多次重放应产出对应发现、必看检查、KB-09 知识且外发投影折叠内部异常类")
    void shouldDiagnoseDeadLetterGiveUpAndRedactErrorClass() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.deadLetter("ta", 189L))
                .thenReturn(ConsoleDeadLetterTaskResponse.builder()
                        .id(189L)
                        .tenantId("ta")
                        .sourceType("OUTBOX")
                        .replayStatus("GIVE_UP")
                        .replayCount(3)
                        .errorClass("io.internal.SecretConnectionException")
                        .payloadRef("s3://bucket/secret/path")
                        .lastReplayResult("503 upstream")
                        .build());

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.DEAD_LETTER,
                DiagnosisTargetType.DEAD_LETTER,
                189L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.modelInvoked()).isFalse();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(DiagnosisFindingCodes.DLQ_REPLAY_GIVE_UP, DiagnosisFindingCodes.DLQ_REPEATED_REPLAY_ATTEMPTS);
        assertThat(outcome.orderedChecks())
                .extracting("code")
                .contains(DiagnosisCheckCodes.INSPECT_DLQ_SOURCE_EXECUTION);
        assertThat(outcome.matchedKnowledgeRefs()).containsExactly(BuiltInDiagnosisKnowledgeCatalog.KB_09_DLQ_GIVE_UP);

        RedactedDiagnosisProjection projection =
                new DiagnosisProjectionBuilder().build(outcome.snapshot(), outcome.matchedKnowledgeRefs());
        assertThat(projection.facts())
                .filteredOn(f -> DiagnosisFactCodes.DLQ_ERROR_CLASS.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("REDACTED_CODE"));
    }

    @Test
    @DisplayName("隔离且存在 DQ 拒收行的文件应命中 DQ/隔离发现与 KB-10 知识且不暴露文件名或路径")
    void shouldDiagnoseQuarantinedFileWithDqViolations() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.fileRecordDetail("ta", 15713L))
                .thenReturn(new ConsoleFileRecordDetailResponse(
                        15713L,
                        "ta",
                        "secret-customer-payroll.csv",
                        "text/csv",
                        "S3",
                        "s3://private/ta/secret-customer-payroll.csv",
                        "batch-dev",
                        Map.of(
                                "checksumStatus",
                                "MISMATCH",
                                "dqRejectedCount",
                                18,
                                "quarantineReasonCode",
                                "ERR_VALIDATION")));
        when(queryService.fileChains(any()))
                .thenReturn(new PageResponse<>(
                        1L,
                        1,
                        200,
                        List.of(new ConsoleFileRecordResponse(
                                15713L,
                                "ta",
                                "CUSTOMER_PAYROLL",
                                "secret-customer-payroll.csv",
                                "QUARANTINED",
                                null,
                                null,
                                NOW,
                                NOW))));

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "auditor",
                Set.of(ConsoleRoles.AUDITOR),
                DiagnosisScenario.FILE_PIPELINE,
                DiagnosisTargetType.FILE_RECORD,
                15713L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().findings())
                .extracting("code")
                .contains(
                        DiagnosisFindingCodes.FILE_CHECKSUM_MISMATCH,
                        DiagnosisFindingCodes.FILE_DQ_VIOLATIONS_PRESENT,
                        DiagnosisFindingCodes.FILE_QUARANTINED);
        assertThat(outcome.matchedKnowledgeRefs())
                .contains(
                        BuiltInDiagnosisKnowledgeCatalog.KB_10_FILE_CHECKSUM,
                        BuiltInDiagnosisKnowledgeCatalog.KB_10_FILE_DQ_VIOLATION,
                        BuiltInDiagnosisKnowledgeCatalog.KB_10_FILE_QUARANTINED);

        RedactedDiagnosisProjection projection =
                new DiagnosisProjectionBuilder().build(outcome.snapshot(), outcome.matchedKnowledgeRefs());
        assertThat(projection.facts())
                .noneSatisfy(f -> assertThat(String.valueOf(f.value())).contains("secret-customer-payroll"));
        assertThat(projection.facts())
                .filteredOn(f -> DiagnosisFactCodes.FILE_BIZ_TYPE.equals(f.code()))
                .singleElement()
                .satisfies(f -> assertThat(f.value()).isEqualTo("REDACTED_CODE"));

        ArgumentCaptor<FileChainQueryRequest> fileChainCaptor = ArgumentCaptor.forClass(FileChainQueryRequest.class);
        verify(queryService).fileChains(fileChainCaptor.capture());
        assertThat(fileChainCaptor.getValue().getTenantId()).isEqualTo("ta");
        assertThat(fileChainCaptor.getValue().getFileId()).isEqualTo("15713");
    }

    @Test
    @DisplayName("超过 200 条死信时按 (tenantId, id) 精确查询仍可授权并采集事实，不退化为首页扫描")
    void shouldDiagnoseDeadLetterBeyondFirstPageUsingExactLookup() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.deadLetter("ta", 501L))
                .thenReturn(ConsoleDeadLetterTaskResponse.builder()
                        .id(501L)
                        .tenantId("ta")
                        .sourceType("JOB_TASK")
                        .replayStatus("GIVE_UP")
                        .replayCount(4)
                        .errorClass("TimeoutException")
                        .payloadRef("s3://bucket/dlq/501")
                        .build());

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        DiagnosisOutcome outcome = orchestrator.diagnoseFacts(new DiagnosisRequest(
                "ta",
                "admin",
                Set.of(ConsoleRoles.ADMIN),
                DiagnosisScenario.DEAD_LETTER,
                DiagnosisTargetType.DEAD_LETTER,
                501L,
                NOW));

        assertThat(outcome.snapshot()).isNotNull();
        assertThat(outcome.snapshot().findings()).extracting("code").contains(DiagnosisFindingCodes.DLQ_REPLAY_GIVE_UP);
        verify(queryService, never()).deadLetters(any());
    }

    @Test
    @DisplayName("跨租户访问死信或文件记录应统一拒绝不可用")
    void shouldDenyCrossTenantDeadLetterAndFileRecord() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.deadLetter("tb", 189L))
                .thenThrow(BizException.of(ResultCode.NOT_FOUND, "dead letter task not found"));
        when(queryService.fileRecordDetail("tb", 15713L))
                .thenReturn(new ConsoleFileRecordDetailResponse(
                        15713L, "ta", "a.csv", "text/csv", "S3", "s3://x/a.csv", "b", null));

        DefaultConsoleAiDiagnosisOrchestrator orchestrator = newOrchestrator(queryService);
        assertThat(orchestrator
                        .diagnoseFacts(new DiagnosisRequest(
                                "tb",
                                "admin",
                                Set.of(ConsoleRoles.ADMIN),
                                DiagnosisScenario.DEAD_LETTER,
                                DiagnosisTargetType.DEAD_LETTER,
                                189L,
                                NOW))
                        .snapshot())
                .isNull();
        assertThat(orchestrator
                        .diagnoseFacts(new DiagnosisRequest(
                                "tb",
                                "admin",
                                Set.of(ConsoleRoles.ADMIN),
                                DiagnosisScenario.FILE_PIPELINE,
                                DiagnosisTargetType.FILE_RECORD,
                                15713L,
                                NOW))
                        .snapshot())
                .isNull();
    }

    @Test
    @DisplayName("死信与文件采数在无权限或下游异常时返回 UNAUTHORIZED 或 NOT_COLLECTED 且不填零")
    void shouldMarkFactsUnauthorizedOrNotCollectedOnMissingScopeOrQueryFailure() {
        ConsoleQueryApplicationService queryService = mock(ConsoleQueryApplicationService.class);
        when(queryService.deadLetter(any(), any())).thenThrow(new IllegalStateException("dlq query down"));
        when(queryService.fileRecordDetail(any(), any())).thenThrow(new IllegalStateException("file detail down"));
        when(queryService.fileChains(any())).thenThrow(new IllegalStateException("file chain down"));

        DefaultDiagnosisFactCollector collector =
                new DefaultDiagnosisFactCollector(providerOf(queryService), null, FIXED_CLOCK);

        DiagnosisFactCollectionResult unauthDlq = collector.collect(
                new DiagnosisRequest(
                        "ta",
                        "u1",
                        Set.of(),
                        DiagnosisScenario.DEAD_LETTER,
                        DiagnosisTargetType.DEAD_LETTER,
                        189L,
                        NOW),
                Set.of());
        assertThat(unauthDlq.facts())
                .isNotEmpty()
                .allSatisfy(f -> assertThat(f.availability().name()).isEqualTo("UNAUTHORIZED"));

        DiagnosisFactCollectionResult failedDlq = collector.collect(
                new DiagnosisRequest(
                        "ta",
                        "admin",
                        Set.of(ConsoleRoles.ADMIN),
                        DiagnosisScenario.DEAD_LETTER,
                        DiagnosisTargetType.DEAD_LETTER,
                        189L,
                        NOW),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(failedDlq.facts())
                .isNotEmpty()
                .allSatisfy(f -> assertThat(f.availability().name()).isEqualTo("NOT_COLLECTED"));

        DiagnosisFactCollectionResult unauthFile = collector.collect(
                new DiagnosisRequest(
                        "ta",
                        "u1",
                        Set.of(),
                        DiagnosisScenario.FILE_PIPELINE,
                        DiagnosisTargetType.FILE_RECORD,
                        15713L,
                        NOW),
                Set.of());
        assertThat(unauthFile.facts())
                .isNotEmpty()
                .allSatisfy(f -> assertThat(f.availability().name()).isEqualTo("UNAUTHORIZED"));

        DiagnosisFactCollectionResult failedFile = collector.collect(
                new DiagnosisRequest(
                        "ta",
                        "admin",
                        Set.of(ConsoleRoles.ADMIN),
                        DiagnosisScenario.FILE_PIPELINE,
                        DiagnosisTargetType.FILE_RECORD,
                        15713L,
                        NOW),
                Set.of(DiagnosisFieldScopes.BASIC_INSTANCE));
        assertThat(failedFile.facts())
                .isNotEmpty()
                .allSatisfy(f -> assertThat(f.availability().name()).isEqualTo("NOT_COLLECTED"));
    }

    private static DefaultConsoleAiDiagnosisOrchestrator newOrchestrator(ConsoleQueryApplicationService queryService) {
        ObjectProvider<ConsoleQueryApplicationService> queryProvider = providerOf(queryService);
        return new DefaultConsoleAiDiagnosisOrchestrator(
                new DefaultDiagnosisAuthorizationPort(queryProvider),
                new DefaultDiagnosisFactCollector(queryProvider, null, FIXED_CLOCK),
                new DefaultDiagnosisRuleEvaluator(),
                BuiltInDiagnosisKnowledgeCatalog.defaultMatcher(),
                new DiagnosisProjectionBuilder(),
                new FailClosedDiagnosisOutboundGate(),
                projection -> Optional.empty(),
                new DiagnosisRankingValidator(),
                FIXED_CLOCK);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }
}
