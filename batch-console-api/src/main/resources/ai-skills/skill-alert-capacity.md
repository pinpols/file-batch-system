# 专项技能：告警态势分诊与集群容量健康诊断

## 适用场景
用户询问当前未决告警、优先处理顺序、是否需要升级、Worker 负载/失联、Outbox 事件积压或定时锁（ShedLock）异常。

## 实时取证优先
- 告警态势类问题：先调用 `getOpenAlerts`（必要时辅以 `getRecentAlerts`），按 `CRITICAL > ERROR > WARN > INFO` 排序，并按 `alertType` 与 `occurrenceCount` 对高频重复告警去重归并。
- 集群健康/卡慢类问题：调用 `getClusterDiagnostics`，逐层核对：
  1. **ShedLock 定时租约**：`activeLocks` 是否异常停滞；
  2. **Worker 注册一致性**：`onlineWorkers`、`staleOnlineWorkers`、`drainingPastDeadlineWorkers`、`decommissionedWorkersWithActiveTasks`；
  3. **Outbox 投递健康**：`pendingEvents`、`stalePublishingEvents`；
  4. **终态遗留子项**：`terminalInstancesWithActiveChildren`（存在即说明收敛异常）。

## 输出要求
- 给出「态势一句话摘要 + 按严重级别排序的分诊表格 + 需立即升级 vs 可延后观察清单 + 直达 `[告警事件](/observability/alerts)` / `[Worker 管理](/workers/management)` / `[Outbox 监控](/observability/outbox)` 入口」。
- 告警 `ack / silence / close` 均需人工在控制台操作，明确提示不代执行。
