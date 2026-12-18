package io.github.pinpols.batch.console.domain.audit.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy.HistoryTurn;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy.TurnInputBudgetResult;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleAiRetrievalPolicy.TurnInputSections;

/**
 * Console AI 字符预算裁剪器（单一职责）：
 * 负责整轮用户输入按优先级确定性裁剪，以及单次只读工具输出摘要截断。
 */
public final class ConsoleAiBudgetTrimmer {

    private ConsoleAiBudgetTrimmer() {}

    public static TurnInputBudgetResult enforceTurnInputBudget(TurnInputSections sections, int maxTurnInputChars) {
        int budget = Math.max(maxTurnInputChars, 1);
        String header = safeString(sections == null ? null : sections.headerSection());
        String contextJson = safeString(sections == null ? null : sections.contextJson());
        String objectSnapshot = safeString(sections == null ? null : sections.objectSnapshot());
        List<HistoryTurn> historyTurns =
                sections == null || EmptyValues.isEmpty(sections.historyTurns()) ? List.of() : sections.historyTurns();
        String currentPrompt = safeString(sections == null ? null : sections.currentPrompt());

        String fullPayload = assemblePayload(header, contextJson, objectSnapshot, historyTurns, currentPrompt, false);
        if (fullPayload.length() <= budget) {
            return new TurnInputBudgetResult(fullPayload, false);
        }

        String questionBlock = formatQuestionBlock(currentPrompt);
        String noticeBlock = formatBudgetNoticeBlock();
        String snapshotBlock = EmptyValues.hasText(objectSnapshot) ? formatSnapshotBlock(objectSnapshot) : "";
        int contextOverhead = "[context]\n\n".length();

        int fixedLength = header.length()
                + contextOverhead
                + snapshotBlock.length()
                + noticeBlock.length()
                + questionBlock.length();
        if (fixedLength >= budget) {
            boolean promptTruncated = questionBlock.length() > budget;
            String emergencyPayload =
                    buildEmergencyBoundedPayload(header, snapshotBlock, noticeBlock, questionBlock, budget);
            return new TurnInputBudgetResult(emergencyPayload, true, promptTruncated);
        }

        int remaining = budget - fixedLength;
        int maxContextAllowance = Math.min(contextJson.length(), remaining);
        String boundedContext = contextJson.substring(0, maxContextAllowance);
        remaining -= boundedContext.length();

        List<HistoryTurn> keptHistory = selectRecentHistoryWithinBudget(historyTurns, remaining);
        String boundedPayload =
                assemblePayload(header, boundedContext, objectSnapshot, keptHistory, currentPrompt, true);
        if (boundedPayload.length() > budget) {
            boundedPayload = boundedPayload.substring(0, budget);
        }
        return new TurnInputBudgetResult(boundedPayload, true);
    }

    public static String boundToolSummary(String rawOutput, int maxToolOutputChars) {
        if (rawOutput == null) {
            return "";
        }
        int limit = Math.max(maxToolOutputChars, 1);
        if (rawOutput.length() <= limit) {
            return rawOutput;
        }
        String marker = ConsoleAiRetrievalPolicy.TOOL_OUTPUT_TRUNCATED_MARKER;
        String suffix = "\n" + marker;
        if (limit <= suffix.length()) {
            return limit <= marker.length() ? marker.substring(0, limit) : marker;
        }
        int prefixLength = limit - suffix.length();
        String prefix = rawOutput.substring(0, prefixLength).stripTrailing();
        return prefix + suffix;
    }

    private static List<HistoryTurn> selectRecentHistoryWithinBudget(
            List<HistoryTurn> historyTurns, int remainingBudget) {
        if (EmptyValues.isEmpty(historyTurns) || remainingBudget <= 0) {
            return List.of();
        }
        List<HistoryTurn> reversed = new ArrayList<>();
        int used = 0;
        for (int i = historyTurns.size() - 1; i >= 0; i--) {
            HistoryTurn turn = historyTurns.get(i);
            String rendered = formatHistoryTurn(turn);
            if (used + rendered.length() > remainingBudget) {
                break;
            }
            reversed.add(turn);
            used += rendered.length();
        }
        Collections.reverse(reversed);
        return reversed;
    }

    private static String buildEmergencyBoundedPayload(
            String header, String snapshotBlock, String noticeBlock, String questionBlock, int budget) {
        if (questionBlock.length() >= budget) {
            return questionBlock.substring(0, budget);
        }
        StringBuilder out = new StringBuilder(budget);
        int remainingForPrefix = budget - questionBlock.length();
        if (noticeBlock.length() <= remainingForPrefix) {
            remainingForPrefix -= noticeBlock.length();
        } else {
            noticeBlock = "";
        }
        if (EmptyValues.hasText(snapshotBlock) && remainingForPrefix > 0) {
            int snapshotLen = Math.min(snapshotBlock.length(), remainingForPrefix);
            out.append(snapshotBlock, 0, snapshotLen);
            remainingForPrefix -= snapshotLen;
        }
        if (EmptyValues.hasText(header) && remainingForPrefix > 0) {
            int headerLen = Math.min(header.length(), remainingForPrefix);
            out.insert(0, header, 0, headerLen);
        }
        out.append(noticeBlock).append(questionBlock);
        return out.length() <= budget ? out.toString() : out.substring(0, budget);
    }

    private static String assemblePayload(
            String header,
            String contextJson,
            String objectSnapshot,
            List<HistoryTurn> historyTurns,
            String currentPrompt,
            boolean includeBudgetNotice) {
        StringBuilder builder = new StringBuilder();
        builder.append(header);
        builder.append("[context]\n").append(contextJson).append('\n');
        if (EmptyValues.hasText(objectSnapshot)) {
            builder.append(formatSnapshotBlock(objectSnapshot));
        }
        for (HistoryTurn turn : historyTurns) {
            builder.append(formatHistoryTurn(turn));
        }
        if (includeBudgetNotice) {
            builder.append(formatBudgetNoticeBlock());
        }
        builder.append(formatQuestionBlock(currentPrompt));
        return builder.toString();
    }

    private static String formatSnapshotBlock(String objectSnapshot) {
        return "[authorized_object_snapshot]\n" + objectSnapshot + '\n';
    }

    private static String formatHistoryTurn(HistoryTurn turn) {
        String question = safeString(turn == null ? null : turn.question());
        String answer = safeString(turn == null ? null : turn.answer());
        return "[previousQuestion]\n" + question + "\n[previousAnswer]\n" + answer + '\n';
    }

    private static String formatBudgetNoticeBlock() {
        return "[budget_notice]\n" + ConsoleAiRetrievalPolicy.TURN_INPUT_TRUNCATED_MARKER + '\n';
    }

    private static String formatQuestionBlock(String currentPrompt) {
        return "[question]\n" + currentPrompt;
    }

    private static String safeString(String value) {
        return value == null ? "" : value;
    }
}
