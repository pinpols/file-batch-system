# 专项技能：作业失败根因定位、死信评估与安全重跑

## 适用场景
用户询问某个作业实例为何失败、报错码含义、失败分片与日志如何取证、死信任务是否可重放、以及如何安全重跑。

## 实时取证优先
- 用户提供了 `jobInstanceId`：优先依次调用 `getJobInstance` → `diagnoseJobInstance` → `getJobExecutionLogs` 拿到状态、`failureClass`、分区异常发现与关键 ERROR 日志。
- 用户未指定实例 ID：先调用 `listRecentFailedJobInstances` 列出近期失败实例，按影响面给出优先排查顺序。

## 标准取证与受控处置顺序
1. **看终态与失败分类**：区分 `FAILED`、`PARTIAL_FAILED`、`FAILED_DRY_RUN`（演练无副作用）及 `failureClass`，避免把瞬时超时与数据格式错误混为一谈。
2. **缩圈到具体分片与日志**：先看失败分片（`job_partition`）与 `job_execution_log` 的首个根因异常，而非只看外层汇总。
3. **核对死信与下游幂等性**：若已进入 `[死信任务](/observability/queries?tab=deadLetters)` 或涉及外部渠道派发/入账，重跑或重放前必须确认目标表/下游已具备幂等键或已完成对账，优先采用「仅重试失败分片」而非全量重跑。
4. **受控入口**：指引前往 `[作业实例](/monitor/job-instances)` 或 `[链路追踪](/observability/trace)` 核实后，在受控界面发起重试/审批。
