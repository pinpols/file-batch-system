# 业务可运营性专项与 AI 故障隔离本地联验报告（2026-12-19）

- **日期**：2026-12-19
- **基线**：后端 `file-batch-system@03b2810c4`（含本轮 `BatchDayMapper.xml` 真实 PG 缺陷修复）、前端 `batch-console@e7ff9b698`
- **验证层级**：本机真实依赖容器（PostgreSQL 17.11 + Flyway v401 + Valkey 8.1.10 + Kafka 4.1.2 + MinIO）与真实 Chromium 浏览器；**不替代目标集群（Staging / 生产）15 分钟长稳压测、真实外部 Provider 账单/合规签审或真机软键盘人工复核**。

---

## 1. 联验期间捕获并修复的真实生产缺陷

- **P0 SQL 缺陷（`BatchDayMapper.xml`）**：本机真实 PostgreSQL 17 运行 `ConsoleOpsSummaryOperabilityIntegrationTest` 首次执行即暴露 `ERROR: column wnr.tenant_id does not exist`——`countUninstantiatedScheduledOccurrences` 的 `not exists` 子查询误引用了 `batch.workflow_node_run.tenant_id`（该表无 `tenant_id` 列，租户隔离通过 `wnr.workflow_run_id = run.id` 与 `run.tenant_id = occurrence.tenant_id = #{tenantId}` 传递）。已移除冗余条件并通过全部真实 PG 集成用例。

---

## 2. 逐项验证结果与证据

### 2.1 `OPS-20261219-01`（O1 应办统计不变式 + O2 双角色 7 卡片与服务端分页）

- **后端真实 PostgreSQL 联验**（`ConsoleOpsSummaryOperabilityIntegrationTest#shouldKeepPlannedTotalInvariantAcrossDualCalendarsAndWorkflowLaunchStages`）：
  - 构造双日历（`CAL_A` / `CAL_B`）同时 `OPEN`、前日遗留未结实例（`2026-12-18`）、当日 `dry_run=true` 实例及 3 节点 Workflow `scheduled_occurrence`。
  - **阶段 0（启动前）**：`openBatchDayCount=2`、`uninstantiatedPlannedJobs=3`、`bizDateTotalJobs=3`（前日遗留与 dry-run 均未污染）。
  - **阶段 1（仅 N1 实例化）**：`uninstantiatedPlannedJobs=2`、`bizDateTotalJobs=3`（总应办 `3 -> 3` 严格不变）。
  - **阶段 2（N1–N3 全部实例化 + 1 条补跑）**：`uninstantiatedPlannedJobs=0`、`bizDateTotalJobs=4`、`waitingJobs=1`、`notStartedJobs=1`。
- **前端真实 Chromium 联验**（`batch-console/e2e/operability-o2-o6-cards.spec.ts`，**2/2 PASS，12.0s**）：
  - 覆盖 `ROLE_TENANT_USER`（值班员）与 `ROLE_AUDITOR`（只读）双角色。
  - 验证 7 张运营卡片正确渲染权威 `bizDateTotalJobs` / `slaAlertCount` / `succeededPendingEffective` / `sentPendingReceipt` / `settlementReadinessPct`（按扣除阻塞项后的保守口径）。
  - 点击「今日等待中」跳转 `/monitor/job-instances?statuses=WAITING`；点击「已发未回执」跳转 `/files/pipeline-obs?tab=dispatches&dispatchStatus=SENT&receiptStatus=PENDING` 并验证向 `/api/console/queries/file-dispatches` 透传 `dispatchStatus=SENT&receiptStatus=PENDING`。

### 2.2 `OPS-20261219-02`（O3 告警隔离 + O4 结果生效聚合与结算/A20 回执）

- **O3 真实 PostgreSQL 联验**（`ConsoleOpsSummaryOperabilityIntegrationTest#shouldIsolateSlaBreachesFromOrdinaryOpenAlerts`）：
  - 构造 2 条普通 `OPEN` 告警 + 1 条 `CRITICAL OPEN` 告警 + 1 条已关闭 `CLOSED` 告警，以及 1 条在途超期实例 + 1 条已恢复 `SUCCESS` 超期实例；验证 `openAlerts=3`、`criticalAlerts=1`、`slaBreaches=1` 严格隔离。
- **O4 真实 PostgreSQL 联验**（`ConsoleOpsSummaryOperabilityIntegrationTest#shouldAggregateEffectiveAndPendingEffectiveAgainstResultVersion`）：
  - 构造 4 条当日 `SUCCESS` 实例（分别关联 `result_version` 状态 `EFFECTIVE`、`PENDING`、`SUPERSEDED` 与无版本行）；验证 `completedEffective=2`（仅 `EFFECTIVE` + 无版本行）、`succeededPendingEffective=1`（仅 `PENDING`，`SUPERSEDED` 不误计）。
- **A20 与真实日结调度联验**：
  - `DispatchReceiptPollIntegrationTest`（`batch-worker-dispatch`，真实 PG + Kafka + MinIO + Valkey）：**3/3 PASS**（覆盖异步 HTTP 回执确认持久化与旧回执不覆盖新投递）。
  - `BatchDaySettleSchedulerTest`（19/19）+ `BatchDayFenceLockModeIntegrationTest`（3/3，真实 PG 共享读者/独占写者栅栏）：**22/22 PASS**。

### 2.3 `OPS-20261219-03`（O5 五组场景校准 + O6 恢复指引）

- **O5 五组负载排空估算校准**（`ConsoleOpsSummaryOperabilityIntegrationTest#shouldCalibrateIntakeDigestAcrossFiveLoadScenarios`）：

| 场景 | 待办数 | 在线并发槽 | 历史均值 / 兜底 | 距截止窗 | 估算排空 | 预警与依据断言 |
|---|---:|---:|---|---:|---:|---|
| ① 空负载 | 0 | 4 | 120s → 2 min（实测） | 180 min | 0 min | `usedDefaultAvgDuration=false`, `usedDefaultCutoff=false` |
| ② 轻载 | 2 | 4 | 120s → 2 min（实测） | 180 min | 1 min | `suggestBackpressureReview=false` |
| ③ 中载 | 8 | 4 | 300s → 5 min（实测） | 60 min | 10 min | 公式 `ceil(8*5/4)=10` 零偏差 |
| ④ 重载 | 20 | 2 | 300s → 5 min（实测） | 30 min | 50 min | `HIGH/CRITICAL`, `suggestBackpressureReview=true` |
| ⑤ 默认兜底 | 0 | 0 | 默认 2 min | 默认 23:00 | 0 min | `usedDefaultAvgDuration=true`, `usedDefaultCutoff=true` |

- 前端 `IntakeDigestWarningBar.vue` 在 Chromium 实测中清晰展示 `avgJobMinutes` 与 `onlineMaxConcurrentSlots` 依据标注。

### 2.4 `AI-REL-03`（本地隔离故障注入对照与紧急回退演练）

- **验证用例**：`ConsoleAiDiagnosisFaultIsolationTest#shouldMeetSloControlBaselineUnderFaultInjectionAndRollbackCleanly`（整类 **6/6 PASS**，1.4s）。
- **实验设计**：对照组 `ranking-enabled=false` 建立确定性事实卡基线；实验组开启 `ranking-enabled=true` 并向 `SpringAiDiagnosisRankingAdapter` 注入 50% `HTTP 503` + 50% 超时（500ms 延迟 > 120ms 硬超时），以 16 个并发故障排序请求饱和 2 槽并发门控并触发熔断，同时并发 40 个只读事实卡请求。
- **实测结果**：
  - 40 个只读事实卡请求 **100% 与对照组逐项一致**，**P95 < 2s**，无信号量泄漏。
  - 紧急回退切 `ranking-enabled=false` 后连续 10 次请求零模型外发，`MODEL_RANKED` 指标严格为 **0**。

---

## 3. 未覆盖与目标环境边界

- 本次验证均在本机单机容器与隔离测试环境下完成；目标集群拓扑（多副本 Orchestrator/Worker 真实网络抖动、15 分钟连续故障压测对照）、真机 iOS/Android 软键盘、真实外部 AI Provider 账单对账及安全/法务/运维合规签审仍须在对应目标环境与发布前门禁中独立签收。
