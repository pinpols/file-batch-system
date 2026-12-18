package io.github.pinpols.batch.console.application.audit;

import lombok.Builder;
import lombok.Value;

import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;

/** Console AI 只读工具集装配参数对象（替代多参数伸缩构造器）。 */
@Value
@Builder
public class AiToolExecutionConfig {

    String tenantId;
    ConsoleQueryApplicationService queryService;
    ConsoleClusterDiagnosticService diagnosticService;
    WorkflowExecutionQueryService workflowExecutionQueryService;

    @Builder.Default
    int maxRows = 10;

    @Builder.Default
    boolean adminAuthorized = false;

    @Builder.Default
    int maxOutputChars = ConsoleAiTools.DEFAULT_MAX_OUTPUT_CHARS;
}
