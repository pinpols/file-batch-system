package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.DictEnum;
import io.github.pinpols.batch.common.enums.WorkflowEdgeType;
import io.github.pinpols.batch.common.enums.WorkflowJoinMode;
import io.github.pinpols.batch.common.enums.WorkflowNodeCode;
import io.github.pinpols.batch.common.enums.WorkflowNodeRunStatus;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.model.WorkflowJoinThreshold;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeRunMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * DAG 解析层：负责工作流节点间的可达性判定，解耦状态机与拓扑。
 *
 * <p>两个方向：
 *
 * <ul>
 *   <li><b>下游（outgoing）</b>：{@link #resolveInitialNodes} / {@link #resolveNextNodes} 按 edge 类型 筛选可
 *       dispatch 的下游节点。edge 类型 {@code ALWAYS / SUCCESS / FAILURE / CONDITION} 决定筛选逻辑（CONDITION 走
 *       {@link WorkflowConditionEvaluator} 解析表达式）。
 *   <li><b>上游（incoming）</b>：{@link #isNodeReadyForDispatch} 校验所有前驱 node_run 达到终态 （{@code SUCCESS /
 *       FAILED / SKIPPED}）且满足 join 规则后方可派发。
 * </ul>
 *
 * <p>Join 规则（{@code ALL / ANY / N_OF}）写入 {@code workflow_node.node_params} 的 {@code joinMode}
 * 字段，避免为 join 配置单独扩一张表；详见 {@link #resolveJoinRule}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultWorkflowDagService implements WorkflowDagService {

    // ── duplicate literal constants ─────────────────────────────────────────
    /** 操作员手工跳过的上游按「已完成」放行下游，区别于条件不命中或级联跳过。 */
    private static final String OPERATOR_SKIPPED_REASON = "OPERATOR_SKIPPED";

    /** DAG 推进口径的终态：等待依赖、就绪与运行中的节点都不能放行下游。 */
    private static final Set<WorkflowNodeRunStatus> DAG_TERMINAL_STATUSES =
            EnumSet.of(WorkflowNodeRunStatus.SUCCESS, WorkflowNodeRunStatus.FAILED, WorkflowNodeRunStatus.SKIPPED);

    private final WorkflowEdgeMapper workflowEdgeMapper;
    private final WorkflowNodeMapper workflowNodeMapper;
    private final WorkflowNodeRunMapper workflowNodeRunMapper;
    private final WorkflowConditionEvaluator workflowConditionEvaluator;
    // R3-P2-4：可选注入 MeterRegistry；DAG advance 热点的 isNodeReadyForDispatch 加 Timer，
    // 可在 Grafana 上观察 N+1 退化（regression on workflow_node_run 索引 / batch size）。
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final AtomicReference<Timer> cachedReadyCheckTimer = new AtomicReference<>();

    private Timer readyCheckTimer() {
        Timer t = cachedReadyCheckTimer.get();
        if (t != null) {
            return t;
        }
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return null;
        }
        Timer created = Timer.builder("batch.workflow.dag.ready_check.duration")
                .description("DefaultWorkflowDagService.isNodeReadyForDispatch latency (DAG advance hot path)")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
        return cachedReadyCheckTimer.compareAndExchange(null, created) == null ? created : cachedReadyCheckTimer.get();
    }

    @Override
    public List<DagNodeResolution> resolveInitialNodes(Long workflowDefinitionId, String payloadJson) {
        return resolveNextNodes(workflowDefinitionId, WorkflowNodeCode.START.code(), true, payloadJson);
    }

    @Override
    public List<DagNodeResolution> resolveInitialNodes(
            List<WorkflowNodeEntity> nodes, List<WorkflowEdgeEntity> edges, String payloadJson) {
        if (EmptyValues.isEmpty(edges)) {
            return List.of();
        }
        Map<String, WorkflowNodeEntity> nodeByCode = new HashMap<>();
        if (nodes != null) {
            for (WorkflowNodeEntity node : nodes) {
                nodeByCode.put(node.getNodeCode(), node);
            }
        }
        List<WorkflowEdgeEntity> matched = new ArrayList<>();
        for (WorkflowEdgeEntity edge : edges) {
            if (!Boolean.TRUE.equals(edge.getEnabled())
                    || !WorkflowNodeCode.START.code().equals(edge.getFromNodeCode())) {
                continue;
            }
            if (matchesOutgoingEdge(edge, true, payloadJson)) {
                matched.add(edge);
            }
        }
        return toResolutions(matched, nodeByCode);
    }

    @Override
    public List<DagNodeResolution> resolveNextNodes(
            Long workflowDefinitionId, String currentNodeCode, boolean success, String payloadJson) {
        if (workflowDefinitionId == null || EmptyValues.isBlank(currentNodeCode)) {
            return List.of();
        }
        List<WorkflowEdgeEntity> outgoingEdges =
                workflowEdgeMapper.selectOutgoingEdges(workflowDefinitionId, currentNodeCode);
        if (EmptyValues.isEmpty(outgoingEdges)) {
            return List.of();
        }
        // S3 / R3-P1-1：批量预取 — 把所有 match 的 toNodeCode 一次性查回来，替代每条 edge 一次 SQL 的 N+1。
        // 先过 matchesOutgoingEdge 过滤再聚合 codes，避免拉无关节点。
        MatchedEdges matched = matchOutgoingEdges(outgoingEdges, success, payloadJson);
        if (matched.edges().isEmpty()) {
            return List.of();
        }
        Map<String, WorkflowNodeEntity> nodeByCode = loadTargetsByCode(workflowDefinitionId, matched.targetCodes());
        return toResolutions(matched.edges(), nodeByCode);
    }

    private MatchedEdges matchOutgoingEdges(
            List<WorkflowEdgeEntity> outgoingEdges, boolean success, String payloadJson) {
        List<WorkflowEdgeEntity> matched = new ArrayList<>(outgoingEdges.size());
        Set<String> wantedCodes = new LinkedHashSet<>();
        for (WorkflowEdgeEntity edge : outgoingEdges) {
            if (!matchesOutgoingEdge(edge, success, payloadJson)) {
                continue;
            }
            matched.add(edge);
            if (edge.getToNodeCode() != null) {
                wantedCodes.add(edge.getToNodeCode());
            }
        }
        return new MatchedEdges(matched, wantedCodes);
    }

    private Map<String, WorkflowNodeEntity> loadTargetsByCode(Long workflowDefinitionId, Set<String> wantedCodes) {
        Map<String, WorkflowNodeEntity> nodeByCode = Collections.emptyMap();
        if (!wantedCodes.isEmpty()) {
            List<WorkflowNodeEntity> nodes =
                    workflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCodesIn(workflowDefinitionId, wantedCodes);
            nodeByCode = new HashMap<>(nodes.size() * 2);
            for (WorkflowNodeEntity node : nodes) {
                nodeByCode.put(node.getNodeCode(), node);
            }
        }
        return nodeByCode;
    }

    private record MatchedEdges(List<WorkflowEdgeEntity> edges, Set<String> targetCodes) {}

    private List<DagNodeResolution> toResolutions(
            List<WorkflowEdgeEntity> matchedEdges, Map<String, WorkflowNodeEntity> nodeByCode) {
        List<DagNodeResolution> resolutions = new ArrayList<>(matchedEdges.size());
        for (WorkflowEdgeEntity edge : matchedEdges) {
            WorkflowNodeEntity nextNode = nodeByCode.get(edge.getToNodeCode());
            if (nextNode == null) {
                resolutions.add(new DagNodeResolution(edge.getToNodeCode(), WorkflowNodeType.END.code()));
                continue;
            }
            resolutions.add(new DagNodeResolution(nextNode.getNodeCode(), nextNode.getNodeType()));
        }
        return resolutions;
    }

    @Override
    public List<DagNodeResolution> resolveNextNodesForRun(
            WorkflowRunEntity run, String currentNodeCode, boolean success, String payloadJson) {
        WorkflowRunExecutionSnapshot snapshot = WorkflowRunExecutionSnapshot.from(run);
        if (snapshot == null) {
            return WorkflowDagService.super.resolveNextNodesForRun(run, currentNodeCode, success, payloadJson);
        }
        List<WorkflowEdgeEntity> outgoing = snapshot.outgoing(currentNodeCode);
        List<DagNodeResolution> resolutions = new ArrayList<>();
        for (WorkflowEdgeEntity edge : outgoing) {
            if (!matchesOutgoingEdge(edge, success, payloadJson)) {
                continue;
            }
            WorkflowNodeEntity target = snapshot.node(edge.getToNodeCode());
            DagNodeResolution nextNodeResolution;
            if (target == null) {
                nextNodeResolution = new DagNodeResolution(edge.getToNodeCode(), WorkflowNodeType.END.code());
            } else {
                nextNodeResolution = new DagNodeResolution(target.getNodeCode(), target.getNodeType());
            }
            resolutions.add(nextNodeResolution);
        }
        return resolutions;
    }

    @Override
    public boolean isNodeReadyForDispatch(
            Long workflowRunId, Long workflowDefinitionId, String nodeCode, String payloadJson) {
        long t0 = System.nanoTime();
        try {
            return isNodeReadyForDispatchInternal(workflowRunId, workflowDefinitionId, nodeCode, payloadJson, null);
        } finally {
            Timer timer = readyCheckTimer();
            if (timer != null) {
                timer.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
            }
        }
    }

    @Override
    public boolean isNodeReadyForRunDispatch(WorkflowRunEntity run, String nodeCode, String payloadJson) {
        if (run == null) {
            return false;
        }
        long t0 = System.nanoTime();
        try {
            Long workflowRunId = run.getId();
            Long workflowDefinitionId = run.getWorkflowDefinitionId();
            WorkflowRunExecutionSnapshot executionSnapshot = WorkflowRunExecutionSnapshot.from(run);
            return isNodeReadyForDispatchInternal(
                    workflowRunId, workflowDefinitionId, nodeCode, payloadJson, executionSnapshot);
        } finally {
            Timer timer = readyCheckTimer();
            if (timer != null) {
                timer.record(System.nanoTime() - t0, TimeUnit.NANOSECONDS);
            }
        }
    }

    private boolean isNodeReadyForDispatchInternal(
            Long workflowRunId,
            Long workflowDefinitionId,
            String nodeCode,
            String payloadJson,
            WorkflowRunExecutionSnapshot snapshot) {
        boolean nodeReadinessIdentityIsIncomplete = workflowRunId == null
                || workflowDefinitionId == null
                || nodeCode == null
                || EmptyValues.isBlank(nodeCode);
        if (nodeReadinessIdentityIsIncomplete) {
            return false;
        }
        WorkflowNodeEntity currentNode = snapshot == null
                ? workflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCode(workflowDefinitionId, nodeCode)
                : snapshot.node(nodeCode);
        // A-3.4: currentNode 为 null 说明节点被中途删除，若贸然继续会在 resolveJoinRule
        // 上 NPE；保守返回 false 避免残留节点被派发。
        if (currentNode == null) {
            log.warn(
                    "workflow node definition missing during dispatch readiness check:"
                            + " workflowRunId={}, workflowDefinitionId={}, nodeCode={} — node may have been"
                            + " deleted mid-run, refusing dispatch",
                    workflowRunId,
                    workflowDefinitionId,
                    nodeCode);
            return false;
        }
        List<WorkflowEdgeEntity> incomingEdges = snapshot == null
                ? workflowEdgeMapper.selectIncomingEdges(workflowDefinitionId, nodeCode)
                : snapshot.incoming(nodeCode);
        boolean nodeHasNoDependencies = EmptyValues.isEmpty(incomingEdges);
        if (nodeHasNoDependencies) {
            // A-3.4: 无入边的节点正常情况下只能是 START；出现非-START 无入边节点
            // 说明 workflow_edge 在 run 期间被改过（软删 / 定义变更），记 WARN 便于排查。
            // 保持"视为就绪"的现有语义以避免工作流死锁，但运维应能从日志发现异常。
            if (!WorkflowNodeType.START.code().equalsIgnoreCase(currentNode.getNodeType())) {
                log.warn(
                        "non-START node {} has no incoming edges: workflowRunId={}, definitionId={} —"
                                + " workflow_edge may have been mutated after workflow_run started",
                        nodeCode,
                        workflowRunId,
                        workflowDefinitionId);
            }
            return true;
        }
        // S3 / R3-P1-2：批量预取所有 fromNodeCode 的 latest run_seq 行，替代 N 次
        // selectLatestByWorkflowRunIdAndNodeCode。
        Set<String> fromCodes = new LinkedHashSet<>();
        for (WorkflowEdgeEntity edge : incomingEdges) {
            if (edge.getFromNodeCode() != null) {
                fromCodes.add(edge.getFromNodeCode());
            }
        }
        Map<String, WorkflowNodeRunEntity> latestRunByCode = Collections.emptyMap();
        if (!fromCodes.isEmpty()) {
            List<WorkflowNodeRunEntity> runs =
                    workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn(workflowRunId, fromCodes);
            latestRunByCode = new HashMap<>(runs.size() * 2);
            for (WorkflowNodeRunEntity r : runs) {
                latestRunByCode.put(r.getNodeCode(), r);
            }
        }
        int matchedCount = 0;
        int terminalCount = 0;
        for (WorkflowEdgeEntity edge : incomingEdges) {
            WorkflowNodeRunEntity predecessorRun = latestRunByCode.get(edge.getFromNodeCode());
            boolean predecessorOutcomePending = predecessorRun == null || !isTerminal(predecessorRun.getNodeStatus());
            if (predecessorOutcomePending) {
                continue;
            }
            terminalCount++;
            if (matchesIncomingEdge(
                    edge, predecessorRun.getNodeStatus(), predecessorRun.getSkipReasonCode(), payloadJson)) {
                matchedCount++;
            }
        }
        JoinRule joinRule = resolveJoinRule(currentNode, incomingEdges.size());
        return switch (joinRule.joinMode()) {
            case ALL -> terminalCount == incomingEdges.size() && matchedCount == incomingEdges.size();
            case ANY -> matchedCount >= 1;
            case N_OF -> matchedCount >= joinRule.joinThreshold();
        };
    }

    @Override
    public List<String> cascadeSkipDownstream(Long workflowRunId, Long workflowDefinitionId, String fromNodeCode) {
        boolean downstreamCascadeIdentityIsIncomplete = workflowRunId == null
                || workflowDefinitionId == null
                || fromNodeCode == null
                || EmptyValues.isBlank(fromNodeCode);
        if (downstreamCascadeIdentityIsIncomplete) {
            return List.of();
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(fromNodeCode);
        Set<String> visited = new HashSet<>();
        List<String> skipped = new ArrayList<>();
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!visited.add(cur)) {
                continue;
            }
            skipUnreachableSuccessors(workflowRunId, workflowDefinitionId, cur, queue, skipped);
        }
        if (!skipped.isEmpty()) {
            log.info(
                    "cascade-skipped {} downstream node(s) of {} on workflow_run {}: {}",
                    skipped.size(),
                    LogSanitizer.value(fromNodeCode),
                    LogSanitizer.value(workflowRunId),
                    LogSanitizer.value(skipped));
        }
        return skipped;
    }

    private void skipUnreachableSuccessors(
            Long workflowRunId, Long workflowDefinitionId, String current, Deque<String> queue, List<String> skipped) {
        List<WorkflowEdgeEntity> outgoing = workflowEdgeMapper.selectOutgoingEdges(workflowDefinitionId, current);
        if (EmptyValues.isEmpty(outgoing)) {
            return;
        }
        for (WorkflowEdgeEntity edge : outgoing) {
            String to = edge.getToNodeCode();
            boolean successorIsMissingOrTerminal =
                    EmptyValues.isBlank(to) || WorkflowNodeCode.END.code().equalsIgnoreCase(to);
            if (successorIsMissingOrTerminal) {
                continue;
            }
            if (!canNeverFire(workflowRunId, workflowDefinitionId, to)) {
                continue;
            }
            List<WorkflowEdgeEntity> incoming = workflowEdgeMapper.selectIncomingEdges(workflowDefinitionId, to);
            SkipReason reason = resolveSkipReason(workflowRunId, incoming);
            if (insertSkippedNodeRunIfAbsent(workflowRunId, workflowDefinitionId, to, reason)) {
                skipped.add(to);
                queue.add(to);
            }
        }
    }

    @Override
    public List<String> cascadeSkipDownstreamForRun(WorkflowRunEntity run, String fromNodeCode) {
        return cascadeSkipDownstreamForRun(run, fromNodeCode, null);
    }

    @Override
    public List<String> cascadeSkipDownstreamForRun(
            WorkflowRunEntity run, String fromNodeCode, String sourcePayloadJson) {
        WorkflowRunExecutionSnapshot snapshot = WorkflowRunExecutionSnapshot.from(run);
        if (snapshot == null) {
            return WorkflowDagService.super.cascadeSkipDownstreamForRun(run, fromNodeCode, sourcePayloadJson);
        }
        if (run.getId() == null || EmptyValues.isBlank(fromNodeCode)) {
            return List.of();
        }
        Deque<String> queue = new ArrayDeque<>();
        queue.add(fromNodeCode);
        Set<String> visited = new HashSet<>();
        List<String> skipped = new ArrayList<>();
        while (EmptyValues.isNotEmpty(queue)) {
            String current = queue.poll();
            if (!visited.add(current)) {
                continue;
            }
            skipFrozenSuccessors(run, snapshot, current, sourcePayloadJson, queue, skipped);
        }
        return skipped;
    }

    private void skipFrozenSuccessors(
            WorkflowRunEntity run,
            WorkflowRunExecutionSnapshot snapshot,
            String current,
            String sourcePayloadJson,
            Deque<String> queue,
            List<String> skipped) {
        for (WorkflowEdgeEntity edge : snapshot.outgoing(current)) {
            String target = edge.getToNodeCode();
            boolean targetNodeIsMissingOrTerminal =
                    EmptyValues.isBlank(target) || WorkflowNodeCode.END.code().equalsIgnoreCase(target);
            if (targetNodeIsMissingOrTerminal) {
                continue;
            }
            if (!canNeverFire(run.getId(), target, snapshot, sourcePayloadJson)) {
                continue;
            }
            SkipReason reason = resolveSkipReason(run.getId(), snapshot.incoming(target));
            if (insertSkippedNodeRunIfAbsent(run.getId(), target, snapshot, reason)) {
                skipped.add(target);
                queue.add(target);
            }
        }
    }

    /** 所有前驱都已终态但汇合规则仍不满足时，此节点不能触发。 */
    private boolean canNeverFire(Long workflowRunId, Long workflowDefinitionId, String nodeCode) {
        List<WorkflowEdgeEntity> incoming = workflowEdgeMapper.selectIncomingEdges(workflowDefinitionId, nodeCode);
        if (EmptyValues.isEmpty(incoming)) {
            return false;
        }
        // S3 / R3-P1-2：批量预取替代 N 次 selectLatestByWorkflowRunIdAndNodeCode
        Set<String> fromCodes = new LinkedHashSet<>();
        for (WorkflowEdgeEntity edge : incoming) {
            if (edge.getFromNodeCode() != null) {
                fromCodes.add(edge.getFromNodeCode());
            }
        }
        Map<String, WorkflowNodeRunEntity> latestRunByCode = Collections.emptyMap();
        if (!fromCodes.isEmpty()) {
            List<WorkflowNodeRunEntity> runs =
                    workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn(workflowRunId, fromCodes);
            latestRunByCode = new HashMap<>(runs.size() * 2);
            for (WorkflowNodeRunEntity r : runs) {
                latestRunByCode.put(r.getNodeCode(), r);
            }
        }
        int matchedCount = 0;
        for (WorkflowEdgeEntity edge : incoming) {
            WorkflowNodeRunEntity pred = latestRunByCode.get(edge.getFromNodeCode());
            if (pred == null || !isTerminal(pred.getNodeStatus())) {
                return false;
            }
            if (matchesIncomingEdge(edge, pred.getNodeStatus(), pred.getSkipReasonCode(), null)) {
                matchedCount++;
            }
        }
        WorkflowNodeEntity node =
                workflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCode(workflowDefinitionId, nodeCode);
        JoinRule joinRule = resolveJoinRule(node, incoming.size());
        return !isJoinSatisfied(joinRule, matchedCount, incoming.size());
    }

    private boolean canNeverFire(
            Long workflowRunId, String nodeCode, WorkflowRunExecutionSnapshot snapshot, String sourcePayloadJson) {
        List<WorkflowEdgeEntity> incoming = snapshot.incoming(nodeCode);
        if (EmptyValues.isEmpty(incoming)) {
            return false;
        }
        Set<String> predecessorCodes = new LinkedHashSet<>();
        for (WorkflowEdgeEntity edge : incoming) {
            if (edge.getFromNodeCode() != null) {
                predecessorCodes.add(edge.getFromNodeCode());
            }
        }
        List<WorkflowNodeRunEntity> runs = EmptyValues.isEmpty(predecessorCodes)
                ? List.of()
                : workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn(workflowRunId, predecessorCodes);
        Map<String, WorkflowNodeRunEntity> latestByCode = new HashMap<>();
        for (WorkflowNodeRunEntity run : runs) {
            latestByCode.put(run.getNodeCode(), run);
        }
        int terminalCount = 0;
        int matchedCount = 0;
        for (WorkflowEdgeEntity edge : incoming) {
            WorkflowNodeRunEntity predecessor = latestByCode.get(edge.getFromNodeCode());
            if (predecessor == null && WorkflowNodeCode.START.code().equalsIgnoreCase(edge.getFromNodeCode())) {
                terminalCount++;
                if (matchesIncomingEdge(edge, WorkflowNodeRunStatus.SUCCESS.code(), null, sourcePayloadJson)) {
                    matchedCount++;
                }
                continue;
            }
            if (predecessor == null || !isTerminal(predecessor.getNodeStatus())) {
                return false;
            }
            terminalCount++;
            if (matchesIncomingEdge(
                    edge, predecessor.getNodeStatus(), predecessor.getSkipReasonCode(), sourcePayloadJson)) {
                matchedCount++;
            }
        }
        if (terminalCount != incoming.size()) {
            return false;
        }
        JoinRule joinRule = resolveJoinRule(snapshot.node(nodeCode), incoming.size());
        return !isJoinSatisfied(joinRule, matchedCount, incoming.size());
    }

    private boolean isJoinSatisfied(JoinRule joinRule, int matchedCount, int incomingEdgeCount) {
        return switch (joinRule.joinMode()) {
            case ALL -> matchedCount == incomingEdgeCount;
            case ANY -> matchedCount >= 1;
            case N_OF -> matchedCount >= joinRule.joinThreshold();
        };
    }

    private boolean insertSkippedNodeRunIfAbsent(
            Long workflowRunId, String nodeCode, WorkflowRunExecutionSnapshot snapshot, SkipReason skipReason) {
        WorkflowNodeRunEntity existing =
                workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(workflowRunId, nodeCode);
        if (existing != null) {
            return false;
        }
        WorkflowNodeEntity node = snapshot.node(nodeCode);
        WorkflowNodeRunEntity row = new WorkflowNodeRunEntity();
        row.setWorkflowRunId(workflowRunId);
        row.setNodeCode(nodeCode);
        row.setNodeType(node == null ? WorkflowNodeType.TASK.code() : node.getNodeType());
        row.setRunSeq(1);
        row.setNodeStatus(WorkflowNodeRunStatus.SKIPPED.code());
        row.setSkipReasonCode(skipReason.code());
        row.setRetryCount(0);
        Instant now = BatchDateTimeSupport.utcNow();
        row.setStartedAt(now);
        row.setFinishedAt(now);
        row.setDurationMs(0L);
        workflowNodeRunMapper.insert(row);
        return true;
    }

    /** 同一 workflow_run 已有同 nodeCode 行则跳过；否则插入 SKIPPED 终态行。 */
    private boolean insertSkippedNodeRunIfAbsent(
            Long workflowRunId, Long workflowDefinitionId, String nodeCode, SkipReason skipReason) {
        WorkflowNodeRunEntity existing =
                workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(workflowRunId, nodeCode);
        if (existing != null) {
            return false;
        }
        WorkflowNodeEntity node =
                workflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCode(workflowDefinitionId, nodeCode);
        String nodeType = node == null ? WorkflowNodeType.TASK.code() : node.getNodeType();
        WorkflowNodeRunEntity row = new WorkflowNodeRunEntity();
        row.setWorkflowRunId(workflowRunId);
        row.setNodeCode(nodeCode);
        row.setNodeType(nodeType);
        row.setRunSeq(1);
        row.setNodeStatus(WorkflowNodeRunStatus.SKIPPED.code());
        row.setSkipReasonCode(skipReason.code());
        row.setRetryCount(0);
        Instant now = BatchDateTimeSupport.utcNow();
        row.setStartedAt(now);
        row.setFinishedAt(now);
        row.setDurationMs(0L);
        workflowNodeRunMapper.insert(row);
        return true;
    }

    private boolean matchesOutgoingEdge(WorkflowEdgeEntity edge, boolean success, String payloadJson) {
        WorkflowEdgeType type = DictEnum.fromCode(WorkflowEdgeType.class, edge.getEdgeType());
        if (type == null) {
            return false;
        }
        return switch (type) {
            case ALWAYS -> true;
            case SUCCESS -> success;
            case FAILURE -> !success;
            case CONDITION -> success && workflowConditionEvaluator.matches(edge.getConditionExpr(), payloadJson);
        };
    }

    private boolean matchesIncomingEdge(
            WorkflowEdgeEntity edge, String predecessorStatus, String predecessorSkipReasonCode, String payloadJson) {
        WorkflowEdgeType type = DictEnum.fromCode(WorkflowEdgeType.class, edge.getEdgeType());
        if (type == null) {
            return false;
        }
        // P2-5 fail-closed：SKIPPED 上游不计入 ALWAYS 边的 match。
        // 旧行为：所有终态（含 SKIPPED）都触发 ALWAYS，使 ALL 模式下 "全部 SKIPPED 上游 + ALWAYS 边" 误 fire。
        // 现在 ALWAYS 只在真正完成（SUCCESS / FAILED）时认账；SKIPPED 上游被视为未触发，
        // ALL 模式的 join 节点会一并被 cascadeSkipDownstream 标 SKIPPED，避免漏过空跑下游。
        WorkflowNodeRunStatus predecessor = nodeRunStatus(predecessorStatus);
        boolean operatorSkipped = OPERATOR_SKIPPED_REASON.equals(predecessorSkipReasonCode);
        return switch (type) {
            case ALWAYS -> isTerminal(predecessor) && (predecessor != WorkflowNodeRunStatus.SKIPPED || operatorSkipped);
            case SUCCESS ->
                predecessor == WorkflowNodeRunStatus.SUCCESS
                        || (predecessor == WorkflowNodeRunStatus.SKIPPED && operatorSkipped);
            case FAILURE -> predecessor == WorkflowNodeRunStatus.FAILED;
            case CONDITION ->
                predecessor == WorkflowNodeRunStatus.SUCCESS
                        && workflowConditionEvaluator.matches(edge.getConditionExpr(), payloadJson);
        };
    }

    private SkipReason resolveSkipReason(Long workflowRunId, List<WorkflowEdgeEntity> incomingEdges) {
        Set<String> predecessorCodes = new LinkedHashSet<>();
        for (WorkflowEdgeEntity edge : incomingEdges) {
            if (edge.getFromNodeCode() != null) {
                predecessorCodes.add(edge.getFromNodeCode());
            }
        }
        List<WorkflowNodeRunEntity> predecessors = EmptyValues.isEmpty(predecessorCodes)
                ? List.of()
                : workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn(workflowRunId, predecessorCodes);
        boolean hasSkippedPredecessor = false;
        for (WorkflowNodeRunEntity predecessor : predecessors) {
            WorkflowNodeRunStatus predecessorStatus = nodeRunStatus(predecessor.getNodeStatus());
            if (predecessorStatus == WorkflowNodeRunStatus.FAILED) {
                return new SkipReason("UPSTREAM_FAILED");
            }
            hasSkippedPredecessor |= predecessorStatus == WorkflowNodeRunStatus.SKIPPED;
        }
        if (hasSkippedPredecessor) {
            return new SkipReason("UPSTREAM_SKIPPED");
        }
        boolean hasConditionEdge = incomingEdges.stream()
                .anyMatch(edge -> WorkflowEdgeType.CONDITION.code().equalsIgnoreCase(edge.getEdgeType()));
        return hasConditionEdge ? new SkipReason("CONDITION_NOT_MATCHED") : new SkipReason("NO_MATCHING_INCOMING_EDGE");
    }

    private record SkipReason(String code) {}

    private static boolean isTerminal(String nodeStatus) {
        return isTerminal(nodeRunStatus(nodeStatus));
    }

    private static boolean isTerminal(WorkflowNodeRunStatus nodeStatus) {
        return nodeStatus != null && DAG_TERMINAL_STATUSES.contains(nodeStatus);
    }

    private static WorkflowNodeRunStatus nodeRunStatus(String nodeStatus) {
        return DictEnum.fromCode(WorkflowNodeRunStatus.class, nodeStatus);
    }

    /** joinMode 写入 workflow_node.node_params，避免为 join 规则单独扩表。 */
    @SuppressWarnings("unchecked")
    private JoinRule resolveJoinRule(WorkflowNodeEntity node, int incomingEdgeCount) {
        int minimumIncomingEdgeCount = Math.max(1, incomingEdgeCount);
        if (node == null || node.getNodeParams() == null || node.getNodeParams().isBlank()) {
            return new JoinRule(WorkflowJoinMode.ALL, minimumIncomingEdgeCount);
        }
        try {
            Object nodeParamsObject = JsonUtils.fromJson(node.getNodeParams(), Object.class);
            if (!(nodeParamsObject instanceof Map<?, ?> nodeParamsMap)) {
                return new JoinRule(WorkflowJoinMode.ALL, minimumIncomingEdgeCount);
            }
            Map<String, Object> params = (Map<String, Object>) nodeParamsMap;
            Object rawJoinMode = params.get("joinMode");
            String joinModeCode = Objects.toString(rawJoinMode, null);
            WorkflowJoinMode joinMode = WorkflowJoinMode.fromCode(joinModeCode);
            if (joinMode == WorkflowJoinMode.ALL) {
                return new JoinRule(joinMode, minimumIncomingEdgeCount);
            }
            if (joinMode == WorkflowJoinMode.ANY) {
                return new JoinRule(joinMode, 1);
            }
            Object rawJoinThreshold = params.get("joinThreshold");
            int threshold = integerValue(rawJoinThreshold);
            if (threshold <= 0) {
                threshold = minimumIncomingEdgeCount;
            }
            threshold = Math.min(threshold, minimumIncomingEdgeCount);
            return new JoinRule(joinMode, threshold);
        } catch (IllegalArgumentException exception) {
            SwallowedExceptionLogger.info(DefaultWorkflowDagService.class, "catch:IllegalArgumentException", exception);

            return new JoinRule(WorkflowJoinMode.ALL, minimumIncomingEdgeCount);
        }
    }

    private int integerValue(Object value) {
        Integer threshold = WorkflowJoinThreshold.parse(value);
        return threshold == null ? 0 : threshold;
    }

    private record JoinRule(WorkflowJoinMode joinMode, int joinThreshold) {}
}
