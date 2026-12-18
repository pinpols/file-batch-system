package io.github.pinpols.batch.console.application.audit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.context.AiObjectContextProvider;
import io.github.pinpols.batch.console.application.audit.context.DeadLetterObjectContextProvider;
import io.github.pinpols.batch.console.application.audit.context.JobInstanceObjectContextProvider;
import io.github.pinpols.batch.console.application.audit.context.WorkflowRunObjectContextProvider;
import io.github.pinpols.batch.console.application.contract.request.auth.AiPageContextRequest;
import io.github.pinpols.batch.console.application.observability.ConsoleQueryApplicationService;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiDiagnosisSummaryResponse;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowExecutionQueryService;

/**
 * 服务端跨限界上下文 AI 对象级上下文解析注册表（Strategy + Registry）：
 * 仅分发白名单内已注册的 {@link AiObjectContextProvider} 策略，严格按当前认证租户二次查库；
 * 跨租户、未注册或不存在对象统一静默返回 empty，不泄露对象存在性。
 */
@Component
public class ConsoleAiObjectContextResolver {

    private final ObjectProvider<WorkflowExecutionQueryService> workflowExecutionQueryServiceProvider;
    private final Map<String, AiObjectContextProvider> providersByType;

    public record ResolvedObjectContext(String promptSnapshot, AiDiagnosisSummaryResponse diagnosis) {}

    /** 兼容单测直接构造，注册默认三类白名单对象解析策略。 */
    public ConsoleAiObjectContextResolver(
            ObjectProvider<WorkflowExecutionQueryService> workflowExecutionQueryServiceProvider,
            ObjectProvider<ConsoleQueryApplicationService> queryServiceProvider) {
        this(
                workflowExecutionQueryServiceProvider,
                List.of(
                        new WorkflowRunObjectContextProvider(workflowExecutionQueryServiceProvider),
                        new JobInstanceObjectContextProvider(queryServiceProvider),
                        new DeadLetterObjectContextProvider(queryServiceProvider)));
    }

    @Autowired
    public ConsoleAiObjectContextResolver(
            ObjectProvider<WorkflowExecutionQueryService> workflowExecutionQueryServiceProvider,
            List<AiObjectContextProvider> providers) {
        this.workflowExecutionQueryServiceProvider = workflowExecutionQueryServiceProvider;
        Map<String, AiObjectContextProvider> registry = new LinkedHashMap<>();
        if (providers != null) {
            for (AiObjectContextProvider provider : providers) {
                if (provider != null && EmptyValues.hasText(provider.supportedObjectType())) {
                    registry.put(provider.supportedObjectType().trim().toUpperCase(Locale.ROOT), provider);
                }
            }
        }
        this.providersByType = Map.copyOf(registry);
    }

    /** 在应用协调层装配租户绑定工具集，避免 audit 领域层直接引用 workflow 上下文。 */
    public ConsoleAiTools createTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows) {
        return createTools(tenantId, queryService, diagnosticService, maxRows, false);
    }

    /** 在应用协调层装配租户绑定工具集，并显式透传实时管理员角色判定（默认 fail-closed）。 */
    public ConsoleAiTools createTools(
            String tenantId,
            ConsoleQueryApplicationService queryService,
            ConsoleClusterDiagnosticService diagnosticService,
            int maxRows,
            boolean adminAuthorized) {
        WorkflowExecutionQueryService workflowService = workflowExecutionQueryServiceProvider.getIfAvailable();
        AiToolExecutionConfig config = AiToolExecutionConfig.builder()
                .tenantId(tenantId)
                .queryService(queryService)
                .diagnosticService(diagnosticService)
                .workflowExecutionQueryService(workflowService)
                .maxRows(maxRows)
                .adminAuthorized(adminAuthorized)
                .build();
        return new ConsoleAiTools(config);
    }

    public Optional<ResolvedObjectContext> resolve(
            String tenantId, AiPageContextRequest pageContext, Map<String, Object> legacyContext) {
        if (EmptyValues.isBlank(tenantId)) {
            return Optional.empty();
        }
        String objectType = extractField(pageContext, legacyContext, true);
        String objectIdRaw = extractField(pageContext, legacyContext, false);
        if (EmptyValues.isBlank(objectType) || EmptyValues.isBlank(objectIdRaw)) {
            return Optional.empty();
        }
        Long id = parsePositiveLong(objectIdRaw);
        if (id == null) {
            return Optional.empty();
        }
        AiObjectContextProvider provider = providersByType.get(objectType.trim().toUpperCase(Locale.ROOT));
        return provider == null ? Optional.empty() : provider.resolve(tenantId, id);
    }

    private static String extractField(
            AiPageContextRequest pageContext, Map<String, Object> legacyContext, boolean wantType) {
        if (pageContext != null) {
            return wantType ? pageContext.getObjectType() : pageContext.getObjectId();
        }
        if (EmptyValues.isEmpty(legacyContext)) {
            return null;
        }
        Object value = legacyContext.get(wantType ? "objectType" : "objectId");
        return value instanceof String text ? text : null;
    }

    private static Long parsePositiveLong(String raw) {
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
