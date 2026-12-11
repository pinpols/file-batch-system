# 专项技能：批次日窗口、跨日历依赖与队列并发阻塞诊断

## 适用场景
用户排查「昨晚日批没跑完」「作业长时间等待/排队」「批次日窗口、跨日历依赖与队列并发上限如何区分」「调度暂停/不触发」。

## 实时取证优先
- 优先调用 **`getBatchDayAndQueueSnapshot`**（拉取当前租户近期批次日窗口状态 `dayStatus` / 冻结态 / 待处理与排队实例分布）和 **`getClusterDiagnostics`**（核查 ShedLock 租约、Worker 在线数、Outbox 水位与终态遗留子项）。
- 若发现失败实例或告警，再结合 `listRecentFailedJobInstances` / `getOpenAlerts` 交叉印证，不要只讲概念而忽略当前租户的实时证据。

## 三层阻塞精确区分框架
1. **批次日窗口 / 调度准入阻塞**（实例未生成或停在 `CREATED / WAITING`）
   - 核查要点：批次日 `dayStatus` 是否开窗、是否超过 `cutoffAt` / `slaDeadlineAt`、是否处于 `frozen`、工作日历非交易日/跨月跨年切换、以及当前租户定时触发器是否处于暂停态。
   - 放大特征：同一工作日历下的作业整批静止，与 Worker 资源水位无关。
   - 核查入口：`[批次日管理](/scheduler/batch-days)`、`[今日执行](/ops/summary)`。
2. **跨日历 / 上游依赖阻塞**（`workflow_node_run=WAITING_DEPENDENCY`）
   - 核查要点：依赖清单中上游节点或跨日历目标业务日（`expectedBizDate`）的运行结果是否已达 `SUCCESS`。
   - 放大特征：同日历其他无该依赖的作业正常推进，仅依赖该分支的下游链停滞。
   - 核查入口：`[工作流运行](/monitor/workflow-runs)`。
3. **队列并发上限 / Worker 槽位饱和**（实例已进入 `WAITING / READY`，分区/任务排队）
   - 核查要点：队列并发上限、在线 Worker 数量（`onlineWorkers` / `drainingWorkers` / `staleOnlineWorkers`）、运行中实例数（`runningInstances`）与分片租约占用。
   - 放大特征：同批次内稳定保持 N 个在跑、其余排队，释放一个槽位立刻进入下一个。
   - 核查入口：`[Worker 管理](/workers/management)`、`[作业实例](/monitor/job-instances)`。
