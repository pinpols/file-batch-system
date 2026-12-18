# 控制面 Launch P0/P1/P2 宿主 JAR 画像与分区裁剪 A/B（2026-12-18）

> 范围：基于主干 `ca73383cc0c8e2a632e2f391c145ab16aec76f88` 加工作区 P0+P1+P2 未提交改动，在宿主 JAR + OrbStack PostgreSQL 17（`benchmark.env` + `pg_stat_statements` + `track_io_timing=on`）上完成 P0 分段计时与 SQL 画像、P1 Trigger 200 rps 四组单变量对照，以及 P2 分区裁剪与后台重查询降频的 1,500 请求同条件 A/B。结论适用于宿主 JAR 诊断口径，不直接替代 Docker `benchmark.yml` 或多宿主生产容量承诺。

## 1. 环境与基线

| 项 | 值 |
|---|---|
| 代码基线 | `main` `ca73383cc0c8e2a632e2f391c145ab16aec76f88` + 工作区 P0/P1/P2 改动 |
| 运行拓扑 | 宿主 JAR：1 Orchestrator（12 launch consumer、平台连接池 60）、1 Trigger（40 连接池 / 32 并发 / 400/s outbox relay）、1 Atomic Worker（24 consumer / 5 batch-claim / report batch） |
| PostgreSQL | OrbStack `batch-postgres-primary` PostgreSQL 17.11；压测期加载 `benchmark.env`（`synchronous_commit=off`、`max_wal_size=4GB`）+ `shared_preload_libraries=pg_stat_statements` + `track_io_timing=on` |
| 负载模型 | 隔离测试租户（`p0p1bench` / `p2abbench`），Atomic SQL 单作业 Workflow，`CAPACITY_BIZ_DATE_CARDINALITY=100`，`max_active_runs_per_biz_date=64` |

## 2. P0：12 阶段计时闭合与持续负载基线（25 rps）

新增 5 个根 Workflow 阶段指标（`workflow_root_launch` / `workflow_root_validation` / `workflow_root_admit_transaction` / `workflow_root_initial_dispatch` / `workflow_root_finalize`），与子 Job 既有 7 阶段共同闭合 launch 耗时：

| 指标 | P0-1（1,500 请求） | P0-2（10,000 请求） |
|---|---:|---:|
| HTTP 200 / 总数 | 1,500 / 1,500（0 KO） | 10,000 / 10,000（0 KO） |
| HTTP p50 / p95 | 61.2 ms / 228.6 ms | 35.7 ms / 502.6 ms |
| 业务终态 SUCCESS / 失败 | 1,500 / 0 | 10,000 / 0 |
| 端到端完成速率 | 12.66/s（118.50 s） | 9.68/s（1,033.45 s） |
| Kafka 健康状态 | `healthy`（0 重启） | `healthy`（0 重启） |
| `workflow_root_launch` 均值 | 498.2 ms | 513.1 ms |
| ↳ `workflow_root_validation` | 39.8 ms | 38.4 ms |
| ↳ `workflow_root_admit_transaction` | 64.6 ms | 63.2 ms |
| ↳ `workflow_root_initial_dispatch` | 374.4 ms（75.1%） | 393.2 ms（76.6%） |
| ↳ `workflow_root_finalize` | 19.4 ms | 18.4 ms |
| ↳ 子 Job 外层三段合计（`validation`+`prepare`+`dispatch`） | 236.0 ms | 256.6 ms |
| ↳ `initial_dispatch` 外层差值 | 138.3 ms | 136.6 ms |

`pg_stat_statements` + `EXPLAIN` 定位到的核心根因：

1. **全库第 1 耗时 SQL**：`WorkflowNodeRunMapper.attachJobInstance`（10k 轮 69.4 s / 均值 6.94 ms），其 `EXISTS (SELECT 1 FROM batch.job_instance ...)` 缺少 `biz_date` 分区键，`EXPLAIN` 实锤在 **37 个分区**上做 `Append`（其中 4 个分区走 `Seq Scan`）。
2. **`job_instance` 热路径无分区裁剪**：`selectByInstanceNo`、`markRunning`、`updateProgress` 及 `selectById`（1,500 轮执行 6,000 次）均未携带 `biz_date`。
3. **后台 I/O 热点 SQL**：`BatchBacklogMetricsScheduler` 每 30 秒执行 `OutboxEventMapper.countDuplicateEventKeysSince`，10k 轮仅运行 33 次即消耗 28.3 s（单次均值 858.8 ms，磁盘 I/O 21.6 s）。

## 3. P1：Trigger 200 rps 四组单变量过载对照（6,000 请求 / 30 s）

| 组别 | 变更变量 | HTTP 200 / 429 | DB 落库数 | 延迟 avg / p95 / max | 排队均耗 | Liveness（p50 / p95 / max） |
|---|---|---:|---:|---|---:|---|
| `base` | 默认（`128/15s`, AIMD off, `18081`） | 5,873 / 127 | 5,873 | 261.2 / 777.7 / 2,020 ms | 291.1 ms | 30/30 OK（13.2 / 56.9 / 80.4 ms） |
| `shortqueue` | `queue=32, wait=3000ms` | 5,770 / 230 | 5,770 | 94.1 / 410.9 / 1,492 ms | 167.2 ms | 30/30 OK（7.5 / 32.2 / 41.0 ms） |
| `aimd` | `AIMD=true` | 6,000 / 0 | 6,000 | 91.8 / 337.5 / 852 ms | 108.1 ms | 30/30 OK（4.7 / 20.4 / 21.1 ms） |
| `mgmtport` | `MANAGEMENT_SERVER_PORT=19081` | 4,076 / 1,924 | 4,076 | 748.1 / 2,694.6 / 4,867 ms | 891.1 ms | 31/31 OK（21.9 / 81.6 / 110.5 ms） |

- 四组均 0 断连、0 5xx、0 重启，客户端 2xx 与 DB `trigger_request` 落库数 100% 相等；抽样 `429` 幂等键调 `GET /api/triggers/launch/status` 全部返回确定 `404`。
- `shortqueue`（`32/3000ms`）在仅多拒 1.7% 流量下将入口均值/p95 分别压低 64%/47%；独立管理端口 `19081` 在后台重压（业务 p95 2.7 s、32% 429）下 liveness 仍 31/31 UP（max 110.5 ms）。

## 4. P2 批次 1：分区裁剪 + 后台降频 1,500 请求 A/B

改动：`WorkflowNodeRunMapper.attachJobInstanceWithBizDate`、`JobInstanceMapper.selectByInstanceNoAndBizDate`、`markRunning`/`updateProgress` 可选 `bizDate` 分区裁剪、`BatchBacklogMetricsScheduler` 重复键扫描默认降频至 5 分钟。

| 指标（1,500 请求 @25 rps，基数 100，64 槽） | 优化前（P0-1） | 优化后（P2-1500） | 变化 |
|---|---:|---:|---:|
| 端到端完成速率 | 12.66/s（118.50 s） | **17.21/s（87.13 s）** | **+35.9%** |
| 注入后排空等待 | 60 s | **27 s** | **-55.0%** |
| 端到端 avg / p95 | 50.78 s / 62.78 s | **28.85 s / 36.66 s** | **-43.2% / -41.6%** |
| `workflow_root_launch` 均值 | 498.2 ms | **331.8 ms** | **-33.4%** |
| `prepare_transaction` 均值 | 103.1 ms | **63.3 ms** | **-38.6%** |
| `instance_transition` 均值 | 10.55 ms | **4.19 ms** | **-60.3%** |
| `attachJobInstance` SQL 均值 / 总耗时 | 4.87 ms / 7,299 ms | **3.09 ms / 4,656 ms** | **-36.6%** |
| `markRunning` / `updateProgress` SQL | Top 10（1,997 / 1,809 ms） | **双双跌出 Top 12** | 37 分区 → 1 分区 |

注：P2-1500 含 20 条 warmup 预热（P0-1 为 1 条烟测），整体增幅含少量 JIT 预热贡献；专项改动点（`instance_transition`、`prepare_transaction`、`attachJobInstance`）降幅明确。

## 5. P2 批次 2：`selectById` / `markExecutionStarted` 分区裁剪复测

针对批次 1 Top 12 中仍存的 6,069 次无分区键 `select * from batch.job_instance where tenant_id = $1 and id = $2` 与 `markExecutionStarted`，新增 `JobInstanceMapper.selectByIdAndBizDate` 及 `markExecutionStartedWithBizDate`，并在 `DefaultTaskAssignmentService`、`DefaultTaskOutcomeService` 透传 `task.getJobInstanceBizDate()`：

- **自动化验证**：`batch-orchestrator` 82/82 受影响单测（含 `MapperXmlTenantGuardArchTest`）、`spotless:check`、`pmd:check` 均 `PASS`。
- **同条件 1,500 请求 @25 rps 复测**：1,500/1,500 `SUCCESS`（0 失败），完成速率 **15.42/s**（窗口 97.26 s，排空 37 s，根 launch 均值 419.3 ms，单机背景负载存在 ~10% 波动，总体稳定在 15.4–17.2/s，较基线 12.66/s 提升 **+22%～+36%**）。
- **SQL 画像变化**：`select * from batch.job_instance where tenant_id = $1 and id = $2`（原 6,069 次 / 2,015 ms）与 `markExecutionStarted`（原 1,500 次 / 1,400 ms）**双双跌出 Top 12**；热路径 `job_instance` 37 分区全扫已清零，剩余 Top 12 均为核心业务表正常单行 INSERT/UPDATE。

## 6. 验证、清理与剩余局限

- **自动化检查**：`batch-trigger`、`batch-orchestrator` 41/41 定向单测（含 `MapperXmlTenantGuardArchTest`）、`spotless:check`、`pmd:check`、`check-script-governance.py` 均 `PASS`。
- **清理与恢复**：专用租户 `p0p1bench`、`p2abbench` 数据均已清空归零；Kafka `orchestrator-trigger-launch` 位点已重置至 latest；OrbStack PostgreSQL 已切回默认本地配置（`synchronous_commit=on`、`shared_preload_libraries=''`）。
- **局限**：宿主 JAR 单 Orchestrator 进程口径不能替代 Docker `benchmark.yml` 或多宿主生产容量基线；下一批待挖热点包括 `select * from batch.job_instance where tenant_id = $1 and id = $2`（每 Job 重复查 4 次、共 6,069 次无分区键查询）及 `initial_dispatch` 外层剩余耗时。
