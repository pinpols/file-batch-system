package io.github.pinpols.batch.console.domain.workflow.web.support;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.pinpols.batch.common.enums.DictEnum;
import io.github.pinpols.batch.common.enums.WorkflowEdgeType;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowEdgeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.WorkflowDefinitionDetailResponse;

/**
 * 把 workflow 定义渲染为 mermaid flowchart 文本。可贴入 GitHub README / PR / 文档站,平台无关。
 *
 * <p>节点形状按 nodeType 选择(START/END=stadium 椭圆,GATEWAY=菱形,WAIT=子流程, JOB/TASK=矩形);边按
 * edgeType 渲染样式(CONDITION 带表达式 label,FAILURE 虚线)。
 */
public final class WorkflowMermaidRenderer {

    private WorkflowMermaidRenderer() {}

    public static String render(WorkflowDefinitionDetailResponse detail) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("flowchart LR\n");
        if (detail == null) {
            return sb.toString();
        }
        if (EmptyValues.hasText(detail.workflowName()) || EmptyValues.hasText(detail.workflowCode())) {
            sb.append("  %% ")
                    .append(detail.workflowName() == null ? "" : detail.workflowName())
                    .append(" · ")
                    .append(detail.workflowCode() == null ? "" : detail.workflowCode())
                    .append(" v")
                    .append(detail.version() == null ? "?" : detail.version())
                    .append("\n");
        }
        Map<String, String> nodeIds = appendNodes(detail, sb);
        appendEdges(detail, sb, nodeIds);
        return sb.toString();
    }

    private static Map<String, String> appendNodes(WorkflowDefinitionDetailResponse detail, StringBuilder sb) {
        Map<String, String> nodeIds = new HashMap<>();
        List<ConsoleWorkflowNodeResponse> nodes = detail.nodes() == null ? List.of() : detail.nodes();
        for (ConsoleWorkflowNodeResponse n : nodes) {
            if (!EmptyValues.hasText(n.nodeCode())) continue;
            String id = sanitizeId(n.nodeCode());
            nodeIds.put(n.nodeCode(), id);
            sb.append("  ").append(id).append(shapeFor(n)).append("\n");
        }
        return nodeIds;
    }

    private static void appendEdges(
            WorkflowDefinitionDetailResponse detail, StringBuilder sb, Map<String, String> nodeIds) {
        List<ConsoleWorkflowEdgeResponse> edges = detail.edges() == null ? List.of() : detail.edges();
        for (ConsoleWorkflowEdgeResponse e : edges) {
            if (!EmptyValues.hasText(e.fromNodeCode()) || !EmptyValues.hasText(e.toNodeCode())) continue;
            String fromNodeCode = e.fromNodeCode();
            String fallbackFromNodeId = sanitizeId(e.fromNodeCode());
            String from = nodeIds.getOrDefault(fromNodeCode, fallbackFromNodeId);
            String toNodeCode = e.toNodeCode();
            String fallbackToNodeId = sanitizeId(e.toNodeCode());
            String to = nodeIds.getOrDefault(toNodeCode, fallbackToNodeId);
            sb.append("  ").append(from).append(arrowFor(e)).append(to).append("\n");
        }
    }

    private static String shapeFor(ConsoleWorkflowNodeResponse n) {
        String label = escapeLabel(displayLabel(n));
        WorkflowNodeType type = DictEnum.fromCode(WorkflowNodeType.class, n.nodeType());
        if (type == null) {
            return "[" + label + "]";
        }
        return switch (type) {
            case START, END -> "([" + label + "])";
            case GATEWAY -> "{" + label + "}";
            case WAIT -> "[[" + label + "]]";
            case TASK, JOB -> "[" + label + "]";
        };
    }

    private static String displayLabel(ConsoleWorkflowNodeResponse n) {
        if (EmptyValues.hasText(n.nodeName())) {
            return n.nodeName() + " · " + n.nodeCode();
        }
        return n.nodeCode();
    }

    private static String arrowFor(ConsoleWorkflowEdgeResponse e) {
        WorkflowEdgeType type = DictEnum.fromCode(WorkflowEdgeType.class, e.edgeType());
        if (type == null) {
            return " --> ";
        }
        if (type == WorkflowEdgeType.CONDITION) {
            String conditionExpr = e.conditionExpr();
            String conditionLabel = EmptyValues.hasText(conditionExpr) ? conditionExpr : "?";
            String escapedConditionLabel = escapeLabel(conditionLabel);
            return " -- \"" + escapedConditionLabel + "\" --> ";
        }
        return switch (type) {
            case FAILURE -> " -. failure .-> ";
            case SUCCESS -> " -- success --> ";
            case ALWAYS, CONDITION -> " --> ";
        };
    }

    /** Mermaid id 只允许 ASCII 字母数字下划线;首字符必须是 ASCII 字母。中文/标点等一律换成 _。 */
    static String sanitizeId(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean asciiAlphaNum = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (asciiAlphaNum || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        char first = sb.isEmpty() ? '_' : sb.charAt(0);
        boolean firstAsciiLetter = (first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z');
        if (!firstAsciiLetter) {
            sb.insert(0, 'n');
        }
        return sb.toString();
    }

    /** Mermaid label 里不允许裸 " / 换行 / 反引号。 */
    static String escapeLabel(String raw) {
        if (raw == null) return "";
        String escapedQuotes = raw.replace("\"", "&quot;");
        String escapedNewlines = escapedQuotes.replace("\n", " ");
        return escapedNewlines.replace("`", "'");
    }
}
