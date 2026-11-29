package io.github.pinpols.batch.console.infrastructure.excel;

import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_CONDITION_EXPR;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_EDGE_TYPE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_FROM_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_PARAMS;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_TYPE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_TO_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_VERSION;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_WORKFLOW_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_WORKFLOW_VERSION;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.KEY_SEP_COLON;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.WF_EDGE_SHEET;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.WF_NODE_SHEET;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.excelRowNo;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.normalize;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.normalizeEnum;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.validation.WorkflowGraphs;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelPreviewWorkbookSupport.WorkbookIssue;

/**
 * ADR-025 §校验项清单 — Excel 导入阶段的纯静态 DAG 拓扑校验。
 *
 * <p>覆盖:V1 环/自环,V2 不可从 START 到达,V3 不可到达 END,V4 nodeParams DSL 引用了不存在的节点, V11 START 唯一/END
 * ≥1/START 无入边/END 无出边,V17 CONDITION 边必填 conditionExpr,V18 DSL 只能引用拓扑序前节点。
 *
 * <p>不覆盖(留给 enable 时 orchestrator WorkflowGraphValidator):V5/V8/V12 output contract、 V9/V10
 * GATEWAY join_mode、V15 calendar/timezone 一致性、V16 WAIT sensor_spec —— Excel 校验阶段 只拦致命拓扑问题,深 JSON
 * spec 解析放在 enable 路径降低 import 复杂度。
 */
final class WorkflowGraphTopologyValidator {

    private WorkflowGraphTopologyValidator() {}

    static List<WorkbookIssue> validate(
            List<Map<String, String>> validWfNodes, List<Map<String, String>> validWfEdges) {
        Map<String, WfGraphCtx> graphs = new LinkedHashMap<>();
        for (Map<String, String> n : validWfNodes) {
            String key = wfTopoKey(n);
            graphs.computeIfAbsent(key, k -> new WfGraphCtx()).nodes.add(n);
        }
        for (Map<String, String> e : validWfEdges) {
            String key = wfTopoKey(e);
            WfGraphCtx g = graphs.get(key);
            if (g != null) {
                g.edges.add(e);
            }
            // 找不到 workflow 的 edge 已在 validateWfEdgeRow 中以 FK 失败标出,这里不重复
        }
        List<WorkbookIssue> issues = new ArrayList<>();
        for (WfGraphCtx g : graphs.values()) {
            validateWorkflowGraph(g, issues);
        }
        return issues;
    }

    private static String wfTopoKey(Map<String, String> row) {
        String v = EmptyValues.hasText(row.get(COL_WORKFLOW_VERSION))
                ? normalize(row.get(COL_WORKFLOW_VERSION))
                : normalize(row.get(COL_VERSION));
        return normalize(row.get(COL_WORKFLOW_CODE)) + KEY_SEP_COLON + v;
    }

    private static final int FALLBACK_ROW_NO = 2;

    private record IndexedWorkflowGraph(
            Map<String, Map<String, String>> byCode,
            Map<String, List<String>> outgoing,
            Map<String, List<String>> incoming,
            Set<String> startCodes,
            Set<String> endCodes) {}

    private static void validateWorkflowGraph(WfGraphCtx g, List<WorkbookIssue> issues) {
        IndexedWorkflowGraph graph = indexWorkflowGraph(g);
        validateStartAndEndNodes(graph, issues);
        validateNoSelfLoopsOrCycles(g, graph, issues);
        validateReachability(graph, issues);
        validateConditionEdges(g, issues);
        validateDslUpstreamReferences(graph, issues);
    }

    private static IndexedWorkflowGraph indexWorkflowGraph(WfGraphCtx g) {
        // 索引:nodeCode -> row(取首个,duplicate 已在 validateWfNodeRow 报过)
        Map<String, Map<String, String>> byCode = new LinkedHashMap<>();
        for (Map<String, String> n : g.nodes) {
            String code = normalize(n.get(COL_NODE_CODE));
            if (EmptyValues.hasText(code)) {
                byCode.putIfAbsent(code, n);
            }
        }
        Map<String, List<String>> outgoing = new HashMap<>();
        Map<String, List<String>> incoming = new HashMap<>();
        for (Map<String, String> e : g.edges) {
            String f = normalize(e.get(COL_FROM_NODE_CODE));
            String t = normalize(e.get(COL_TO_NODE_CODE));
            if (!EmptyValues.hasText(f) || !EmptyValues.hasText(t)) {
                continue;
            }
            outgoing.computeIfAbsent(f, k -> new ArrayList<>()).add(t);
            incoming.computeIfAbsent(t, k -> new ArrayList<>()).add(f);
        }
        Set<String> startCodes = new LinkedHashSet<>();
        Set<String> endCodes = new LinkedHashSet<>();
        for (Map.Entry<String, Map<String, String>> e : byCode.entrySet()) {
            String type = normalizeEnum(e.getValue().get(COL_NODE_TYPE));
            if ("START".equals(type)) {
                startCodes.add(e.getKey());
            } else if ("END".equals(type)) {
                endCodes.add(e.getKey());
            }
        }
        return new IndexedWorkflowGraph(byCode, outgoing, incoming, startCodes, endCodes);
    }

    private static void addIssue(
            List<WorkbookIssue> issues,
            String sheet,
            Map<String, String> row,
            int fallbackRowNo,
            String column,
            String message) {
        int issueRowNo = excelRowNo(row, fallbackRowNo);
        issues.add(new WorkbookIssue(sheet, issueRowNo, column, message));
    }

    // V11 — START 数量、END 数量、START 入边、END 出边
    private static void validateStartAndEndNodes(IndexedWorkflowGraph graph, List<WorkbookIssue> issues) {
        Map<String, Map<String, String>> byCode = graph.byCode();
        if (EmptyValues.isEmpty(graph.startCodes()) && EmptyValues.isNotEmpty(byCode)) {
            // 没有 START 节点,挑首节点定位
            Map<String, String> first = byCode.values().iterator().next();
            addIssue(issues, WF_NODE_SHEET, first, FALLBACK_ROW_NO, COL_NODE_TYPE, "workflow graph missing START node");
        }
        if (EmptyValues.isEmpty(graph.endCodes()) && EmptyValues.isNotEmpty(byCode)) {
            Map<String, String> first = byCode.values().iterator().next();
            addIssue(
                    issues,
                    WF_NODE_SHEET,
                    first,
                    FALLBACK_ROW_NO,
                    COL_NODE_TYPE,
                    "workflow graph requires at least 1 END node");
        }
        if (graph.startCodes().size() > 1) {
            for (String s : graph.startCodes()) {
                Map<String, String> row = byCode.get(s);
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        row,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph has multiple START nodes: " + graph.startCodes());
            }
        }
        for (String s : graph.startCodes()) {
            if (EmptyValues.isNotEmpty(graph.incoming().getOrDefault(s, List.of()))) {
                Map<String, String> row = byCode.get(s);
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        row,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "START node cannot have incoming edges: " + s);
            }
        }
        for (String e : graph.endCodes()) {
            if (EmptyValues.isNotEmpty(graph.outgoing().getOrDefault(e, List.of()))) {
                Map<String, String> row = byCode.get(e);
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        row,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "END node cannot have outgoing edges: " + e);
            }
        }
    }

    // V1 — self-loop + cycle
    private static void validateNoSelfLoopsOrCycles(
            WfGraphCtx g, IndexedWorkflowGraph graph, List<WorkbookIssue> issues) {
        int fallbackEdgeRow = FALLBACK_ROW_NO;
        for (Map<String, String> e : g.edges) {
            String f = normalize(e.get(COL_FROM_NODE_CODE));
            String t = normalize(e.get(COL_TO_NODE_CODE));
            if (EmptyValues.hasText(f) && f.equals(t)) {
                addIssue(issues, WF_EDGE_SHEET, e, fallbackEdgeRow, COL_TO_NODE_CODE, "self-loop edge on node: " + f);
            }
            fallbackEdgeRow++;
        }
        Map<String, Integer> color = new HashMap<>();
        for (String n : graph.byCode().keySet()) {
            if (color.getOrDefault(n, 0) == 0) {
                dfsCycle(n, graph.outgoing(), color, graph.byCode(), FALLBACK_ROW_NO, issues);
            }
        }
    }

    // V2（从 START 不可达）+ V3（无法到达 END）
    private static void validateReachability(IndexedWorkflowGraph graph, List<WorkbookIssue> issues) {
        Map<String, Map<String, String>> byCode = graph.byCode();
        Set<String> reachFromStart = WorkflowGraphs.reachableFrom(graph.startCodes(), graph.outgoing());
        if (EmptyValues.isNotEmpty(graph.startCodes())) {
            for (String code : byCode.keySet()) {
                if (!reachFromStart.contains(code)) {
                    Map<String, String> row = byCode.get(code);
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            row,
                            FALLBACK_ROW_NO,
                            COL_NODE_CODE,
                            "node unreachable from START: " + code);
                }
            }
        }
        Set<String> reachToEnd = WorkflowGraphs.reachableFrom(graph.endCodes(), graph.incoming());
        if (EmptyValues.isNotEmpty(graph.endCodes())) {
            for (String code : byCode.keySet()) {
                boolean nonEndNodeCannotReachAnyEnd =
                        !reachToEnd.contains(code) && !graph.endCodes().contains(code);
                if (nonEndNodeCannotReachAnyEnd) {
                    Map<String, String> row = byCode.get(code);
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            row,
                            FALLBACK_ROW_NO,
                            COL_NODE_CODE,
                            "node cannot reach any END: " + code);
                }
            }
        }
    }

    // V17 — CONDITION edge 必填 conditionExpr
    private static void validateConditionEdges(WfGraphCtx g, List<WorkbookIssue> issues) {
        int rowNo = FALLBACK_ROW_NO;
        for (Map<String, String> e : g.edges) {
            String type = normalizeEnum(e.get(COL_EDGE_TYPE));
            String expr = normalize(e.get(COL_CONDITION_EXPR));
            if ("CONDITION".equals(type) && !EmptyValues.hasText(expr)) {
                addIssue(
                        issues,
                        WF_EDGE_SHEET,
                        e,
                        rowNo,
                        COL_CONDITION_EXPR,
                        "CONDITION edge requires non-empty condition_expr");
            }
            rowNo++;
        }
    }

    // V4 / V18 — DSL refs 必须存在 & 必须是拓扑序前(ancestor)
    private static void validateDslUpstreamReferences(IndexedWorkflowGraph graph, List<WorkbookIssue> issues) {
        Map<String, Map<String, String>> byCode = graph.byCode();
        Map<String, Set<String>> ancestors = computeAncestors(byCode.keySet(), graph.outgoing(), graph.startCodes());
        for (Map.Entry<String, Map<String, String>> e : byCode.entrySet()) {
            Map<String, String> n = e.getValue();
            String params = n.get(COL_NODE_PARAMS);
            if (!EmptyValues.hasText(params)) {
                continue;
            }
            Set<String> ancSet = ancestors.getOrDefault(e.getKey(), Set.of());
            for (String ref : WorkflowGraphs.dslNodeReferences(params)) {
                if (!byCode.containsKey(ref)) {
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            n,
                            FALLBACK_ROW_NO,
                            COL_NODE_PARAMS,
                            "node_params DSL references missing node: " + ref);
                    continue;
                }
                if (!ancSet.contains(ref)) {
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            n,
                            FALLBACK_ROW_NO,
                            COL_NODE_PARAMS,
                            "node_params DSL can only reference upstream nodes; '"
                                    + ref
                                    + "' is not an ancestor of '"
                                    + e.getKey()
                                    + "'");
                }
            }
        }
    }

    // 环检测不与编排器共享：这里发现环后继续检查其余节点，可能在多处上报；编排器遇到第一个环就停止。
    private static void dfsCycle(
            String node,
            Map<String, List<String>> outgoing,
            Map<String, Integer> color,
            Map<String, Map<String, String>> byCode,
            int fallback,
            List<WorkbookIssue> issues) {
        color.put(node, 1);
        for (String next : outgoing.getOrDefault(node, List.of())) {
            Integer c = color.getOrDefault(next, 0);
            if (c == 1) {
                Map<String, String> n = byCode.get(node);
                int issueRowNo = n == null ? fallback : excelRowNo(n, fallback);
                issues.add(new WorkbookIssue(
                        WF_EDGE_SHEET,
                        issueRowNo,
                        COL_TO_NODE_CODE,
                        "topology cycle detected through edge: " + node + " -> " + next));
                return;
            }
            if (c == 0) {
                dfsCycle(next, outgoing, color, byCode, fallback, issues);
            }
        }
        color.put(node, 2);
    }

    // 祖先计算不与编排器共享：它只服务于 Excel 校验的 V18（DSL 只能引用上游节点），遍历语义专属于该检查。
    /** 给每个节点算出可达的祖先集合。从每个 START 出发,沿 outgoing 边游走,把 source + source 的祖先并入 target 的祖先。 */
    private static Map<String, Set<String>> computeAncestors(
            Set<String> allCodes, Map<String, List<String>> outgoing, Set<String> startCodes) {
        Map<String, Set<String>> ancestors = new HashMap<>();
        for (String code : allCodes) {
            ancestors.put(code, new HashSet<>());
        }
        for (String s : startCodes) {
            walkAncestors(s, outgoing, ancestors, new HashSet<>());
        }
        return ancestors;
    }

    private static void walkAncestors(
            String node, Map<String, List<String>> outgoing, Map<String, Set<String>> ancestors, Set<String> visited) {
        if (!visited.add(node)) {
            return;
        }
        for (String next : outgoing.getOrDefault(node, List.of())) {
            Set<String> nextAnc = ancestors.get(next);
            if (nextAnc != null) {
                nextAnc.add(node);
                Set<String> nodeAnc = ancestors.get(node);
                if (nodeAnc != null) {
                    nextAnc.addAll(nodeAnc);
                }
            }
            walkAncestors(next, outgoing, ancestors, visited);
        }
    }

    private static final class WfGraphCtx {
        final List<Map<String, String>> nodes = new ArrayList<>();
        final List<Map<String, String>> edges = new ArrayList<>();
    }
}
