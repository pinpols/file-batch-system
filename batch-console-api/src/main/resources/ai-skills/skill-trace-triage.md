# 专项技能：全链路 Trace 追踪与四阶段卡点定位

## 适用场景
用户询问如何使用 Trace ID / 链路 ID 排查卡点，或排查「文件未到、依赖未满足、执行失败、结果未确认」四类问题的区分与定位。

## 实时取证优先
- 若提问中带有具体 `traceId`，**优先调用 `searchByTraceId(traceId)`** 拉取该链路跨文件、工作流、作业实例、Outbox、执行日志、告警与死信的统一快照。
- 若尚未给出 `traceId`，先基于平台真实链路给出精准判定口径，并引导用户前往 `[链路追踪](/observability/trace)` 输入 `traceId` 或直接粘贴 `traceId` / `jobInstanceId` / `workflowRunId` 深入取证。

## 本系统真实主链与四象限判定矩阵
主链唯一状态路径：`文件到达(file_record / pipeline) → 编排/依赖(workflow_run / workflow_node_run) → 派发建实例(job_instance / job_partition) → 事务发件箱(outbox_event → Kafka) → Worker 领取执行(CLAIM / EXECUTE) → 结果回报(REPORT)`。

| 卡点阶段 | 核心判据（查哪些对象/状态） | 典型表象 | 优先核查入口 |
| :--- | :--- | :--- | :--- |
| **1. 文件未到 / 解析失败** | `file_record` 无批次日到达记录、到达组未齐、或 `file_pipeline` / 文件错误记录报错 | 下游工作流/作业完全未触发，`workflow_run` 无记录 | `[文件管理](/files/list)` |
| **2. 依赖未满足** | `workflow_node_run` 为 `WAITING_DEPENDENCY` 或 `PENDING`，存在未满足的上游作业或跨日历等待 | `workflow_run` 已运行但节点未建 `job_instance` | `[工作流运行](/monitor/workflow-runs)` |
| **3. 执行失败** | `job_instance` 为 `FAILED / PARTIAL_FAILED`，`job_execution_log` 有 ERROR，可能伴随 `failureClass` 或死信 | 实例/分片进入失败终态或持续 `RETRYING` | `[作业实例](/monitor/job-instances)`、[死信任务](/observability/queries?tab=deadLetters) |
| **4. 结果未确认** | 子作业已达终态或 Worker 已结束，但 `workflow_node_run` 仍停留在 `READY / RUNNING`，或 `outbox_delivery` 存在积压/投递失败 | **切忌盲目重跑**（防重复入账/副作用），需先查 Outbox 回报与终端子项收敛 | `[Outbox 监控](/observability/outbox)`、[集群诊断](/ops/summary) |
