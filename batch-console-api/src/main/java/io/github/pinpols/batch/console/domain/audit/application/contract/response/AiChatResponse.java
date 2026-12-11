package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.util.List;

import lombok.Data;

@Data
public class AiChatResponse {

    private String requestId;
    private String traceId;
    private String sessionId;
    private String promptCategory;
    private String promptDecision;
    private String modelName;
    private String answer;
    private String refusalReason;
    private List<AiSourceResponse> sources = List.of();
    private AiDiagnosisSummaryResponse diagnosis;
}
