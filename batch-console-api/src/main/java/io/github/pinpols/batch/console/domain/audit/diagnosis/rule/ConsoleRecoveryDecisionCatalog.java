package io.github.pinpols.batch.console.domain.audit.diagnosis.rule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 8 类典型批量异常的确定性恢复决策目录（与前端 {@code recoveryDecisionTable.ts} 及 Console AI 诊断 Harness 共享同一套编码与规则）。
 */
public final class ConsoleRecoveryDecisionCatalog {

    public enum RiskLevel {
        HIGH(0),
        MEDIUM(1),
        LOW(2);

        private final int priority;

        RiskLevel(int priority) {
            this.priority = priority;
        }

        public int priority() {
            return priority;
        }
    }

    public record RecoveryRule(
            String code,
            RiskLevel risk,
            boolean forbidBlindRetry,
            String verifyFirst,
            String recommendedAction,
            String impactScope,
            List<String> matchTokens) {}

    private static final List<RecoveryRule> RULES = List.of(
            new RecoveryRule(
                    "EXTERNAL_RESULT_UNKNOWN",
                    RiskLevel.HIGH,
                    true,
                    "先查对端回执状态、渠道回执表或外部请求号（externalRequestId）对账结果。",
                    "确认对端未收到后再使用新幂等键重发；若对端已接收则补录回执，严禁直接重发。",
                    "盲目重发可能导致对端重复入账或生成重复外部文件。",
                    List.of("UNKNOWN", "TIMEOUT", "OUTCOME_UNKNOWN", "READ_TIMEOUT", "AMBIGUOUS")),
            new RecoveryRule(
                    "DISPATCH_SENT_RECEIPT_PENDING",
                    RiskLevel.HIGH,
                    true,
                    "核对发送时间、回执超时窗口及是否存在跨业务日未闭环回执。",
                    "等待对端回执或触发主动回执查询；如需重发须保留原记录并隔离新 attempt。",
                    "未收到回执前不能认定对方已签收，相关业务日日结应保持待确认。",
                    List.of("RECEIPT_PENDING", "DISPATCH_SENT", "PENDING_RECEIPT", "AWAITING_RECEIPT")),
            new RecoveryRule(
                    "LATE_OR_CONFLICT_RECEIPT",
                    RiskLevel.MEDIUM,
                    true,
                    "比对回执携带的 attempt 与 externalRequestId 是否属于当前最新有效发送。",
                    "忽略旧 attempt 的迟到回执，以最新生效版本与对应请求号的回执为准。",
                    "若未按 attempt/requestId 隔离，旧回执会错误覆写最新交付状态。",
                    List.of("LATE_RECEIPT", "RECEIPT_CONFLICT", "STALE_ATTEMPT", "RESEND_ISOLATION")),
            new RecoveryRule(
                    "UPSTREAM_FILE_MISSING",
                    RiskLevel.MEDIUM,
                    false,
                    "查看到达组治理中缺失文件名、业务日与入站渠道状态。",
                    "联系上游补传或在文件中心人工上传补齐；确认全部必需文件到达后触发工作流。",
                    "下游关联工作流会持续等待，可能挤占业务日截止窗口。",
                    List.of("FILE_NOT_FOUND", "MISSING_FILE", "ARRIVAL_INCOMPLETE", "WAITING_FILE")),
            new RecoveryRule(
                    "PARTITION_PARTIAL_FAILURE",
                    RiskLevel.LOW,
                    false,
                    "查看失败分片清单与错误明细，确认已成功分片无脏写。",
                    "使用仅重试失败分片定向恢复，无需整批重跑已成功分片。",
                    "仅影响失败分片对应数据范围，定向重试可最小化恢复耗时。",
                    List.of("PARTIAL_FAILED", "PARTITION_FAILED", "SHARD_FAILED", "CHUNK_ERROR")),
            new RecoveryRule(
                    "WORKER_CAPACITY_OR_LOCK_CONFLICT",
                    RiskLevel.MEDIUM,
                    false,
                    "检查 Worker 在线槽位水位、队列积压与是否存在僵尸租约。",
                    "先清理过期租约或错峰调度；若持续接近截止时间，扩容 Worker 或评估准入反压。",
                    "延长排队消化耗时，高负载下可能触发多个作业连锁 SLA 预警。",
                    List.of("LEASE", "LOCK_CONFLICT", "QUEUE_FULL", "CAPACITY", "CONCURRENT_LIMIT", "BACKPRESSURE")),
            new RecoveryRule(
                    "CONFIG_OR_SCHEMA_MISMATCH",
                    RiskLevel.LOW,
                    true,
                    "查看校验错误明细定位具体 Sheet、行号与列名或模板规则。",
                    "修正配置包或文件模板并发布新版本后重新发起，不要在旧配置下反复重试。",
                    "重复重试必然再次失败，且会污染失败计数与告警噪声。",
                    List.of("SCHEMA", "VALIDATION", "TEMPLATE", "MAPPING", "PARSE_ERROR", "INVALID_ARGUMENT")),
            new RecoveryRule(
                    "BATCH_DAY_CLOSED_OR_CUTOFF",
                    RiskLevel.HIGH,
                    true,
                    "在业务日治理核对当前 dayStatus（CUTOFF / SETTLED）与关账原因。",
                    "按权限走受控重开或批次日重放审批流程，禁止绕过日结门禁直接改数。",
                    "涉及已归档或已对账业务日，须保留完整审计轨迹与版本隔离。",
                    List.of("BATCH_DAY_CLOSED", "CUTOFF", "SETTLED", "DAY_CLOSED")));

    private ConsoleRecoveryDecisionCatalog() {}

    public static List<RecoveryRule> allRules() {
        return RULES;
    }

    /** 根据诊断发现编码或失败信号匹配确定性恢复规则，按风险等级降序返回。 */
    public static List<RecoveryRule> matchSignals(List<String> signals) {
        if (EmptyValues.isEmpty(signals)) {
            return List.of();
        }
        StringBuilder builder = new StringBuilder();
        for (String signal : signals) {
            if (EmptyValues.hasText(signal)) {
                builder.append(signal.trim().toUpperCase(Locale.ROOT)).append(' ');
            }
        }
        String haystack = builder.toString();
        if (EmptyValues.isBlank(haystack)) {
            return List.of();
        }
        List<RecoveryRule> matched = new ArrayList<>();
        for (RecoveryRule rule : RULES) {
            boolean directMatch = haystack.contains(rule.code());
            boolean tokenMatch = rule.matchTokens().stream().anyMatch(haystack::contains);
            if (directMatch || tokenMatch) {
                matched.add(rule);
            }
        }
        matched.sort(Comparator.comparingInt(rule -> rule.risk().priority()));
        return List.copyOf(matched);
    }
}
