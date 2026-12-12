package io.github.pinpols.batch.console.domain.audit.application.ai;

import java.util.List;

/**
 * 可替换的聊天模型执行端口（将 Spring AI / 外部供应商 SDK 隔离在适配器之后，承接 BE-AI-REV-4 与后续推理拆分边界）。
 *
 * <p>编排层只依赖本端口与不可变调用载荷，不直接耦合具体供应商 SDK 客户端或异常类型。
 */
public interface ConsoleAiModelExecutionPort {

    ModelExecutionResponse execute(ModelExecutionRequest request, ConsoleAiApplicationService.StreamObserver observer);

    record ModelExecutionRequest(
            String requestId,
            String systemPrompt,
            String userPrompt,
            List<String> historyMessages,
            boolean streaming,
            boolean toolsEnabled) {

        public ModelExecutionRequest {
            historyMessages = historyMessages == null ? List.of() : List.copyOf(historyMessages);
        }
    }

    record ModelExecutionResponse(
            String providerName, String modelName, String content, Integer promptTokens, Integer completionTokens) {}
}
