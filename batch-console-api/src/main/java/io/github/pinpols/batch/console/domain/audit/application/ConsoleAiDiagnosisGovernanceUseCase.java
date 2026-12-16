package io.github.pinpols.batch.console.domain.audit.application;

import java.time.YearMonth;
import java.util.Set;

import io.github.pinpols.batch.console.domain.audit.application.contract.request.ConsoleAiDiagnosisFeedbackRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisFeedbackResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleAiDiagnosisSummaryResponse;

/**
 * Console AI 诊断反馈与单租户治理聚合应用用例接口（H10 / H11）。
 *
 * <p>隔离 Web 层与基础设施实现，确保 {@code ..web..} 仅依赖 {@code ..application..} 接口。
 */
public interface ConsoleAiDiagnosisGovernanceUseCase {

    ConsoleAiDiagnosisFeedbackResponse recordFeedback(
            String tenantId, String operatorId, Set<String> actorRoles, ConsoleAiDiagnosisFeedbackRequest request);

    ConsoleAiDiagnosisSummaryResponse summarizeGovernance(String tenantId, YearMonth month);
}
