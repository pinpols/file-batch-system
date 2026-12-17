# 本地 benchmark 10 万请求容量压测（2026-12-04）

> 目标：在 `benchmark.env` + `benchmark.yml` 的隔离本地拓扑上完成 100,000 请求容量画像，分别记录过载上界与可持续业务轮次，并给出瓶颈证据。结论只适用于本轮 8 核 / 约 8 GiB Docker 单机拓扑，不构成生产容量承诺。

## 结论摘要

- **200 rps 轮次是过载上界，不是可用的业务容量**：100,000 次尝试中只有 6,539 次 HTTP 2xx（6.54%），93,461 次失败；其中 83.52% 为连接被提前关闭、14.49% 为 429、1.99% 为拒绝连接。Trigger 在轮内重启 4 次，健康检查多次超过 5 s。
- **25 rps 轮次 HTTP 侧全部成功**：100,000 请求、0 KO，p95 568 ms、吞吐 24.99/s；但编排侧 launch 管线只能维持约 **5.03 个根运行/秒**，注入结束后的测量窗口内仅 22,876 个根运行完成，约 7.7 万请求仍在 Kafka/未 launch 状态，业务收敛远未完成。
- **瓶颈已从准入转移到 launch 事务链路**：`max_active_runs_per_biz_date=64` 已把 `workflow_launch_wait` 压到 0，说明业务槽位不再是限制；持续吞吐受单次 launch 事务时长与 PG 争用限制。增加 consumer 在历史对照中反而更慢，不能作为扩容手段。
- **25 rps 轮次被环境稳定性门禁标记为不可比**：Kafka 在轮内出现 1 次 broker/controller 不稳定事件，结束时健康状态为 `unhealthy`，容量脚本判定 `Stable during profile: no`。HTTP 与数据库终态证据仍可用于定位瓶颈，但本轮不能作为干净的容量基线，需在 Kafka 恢复健康后重跑。

### 2026-12-17 复核说明

以下保留原轮记录。涉及速率、阶段计时和过载归因时，以本说明为准。本次只复核原始报告和压测版本 `5619131da`，未重新压测。

- 轮次 B 的 **5.033/s** 是根 Workflow 成功完成速率（22,876 ÷ 4,544.896 s）。关联运行数为 22,980，另有 104 个非终态。不能用完成速率反推出单次 launch 耗时。
- 按原始报告 `p2-capacity-profile-p2-10w-20261204c.md` 的每阶段 Count delta 加权两副本均值，子 Job 的校验、准备、派发约为 319、578、810 ms，外层均值之和约 **1.71 s**。计划、资源调度、物化、状态迁移已计入派发，不能重复相加。原文约 2 s 不作为根 Workflow 实测耗时。该轮关闭 SQL 语句统计，不能据此确定每次 SQL 次数或主要慢语句。
- 轮次 A 的提前关闭为 78,058 次，占失败请求 83.52%，占全部尝试 78.06%。[压测覆盖配置](../../deploy/docker/compose/benchmark.yml) 将 Trigger 池和并发上限设为 40/32，排队上限 128、最长 15 s。[应用配置](../../deploy/docker/compose/app.yml) 已使用同端口 liveness。探针超时与重启同时出现，缺少退出触发方的证据。

## 1. 范围与环境

| 项 | 值 |
|---|---|
| 代码基线 | `main` `5619131da64a89c03789d3a8ed2cac11ded3ba2c`，工作区干净 |
| 应用镜像 | 按 HEAD 构建的 `batch-{console-api,trigger,orchestrator,worker-atomic}:dev`，OCI revision 均为 `5619131da…` |
| 拓扑 | `benchmark.yml` + `benchmark.env`：1 Trigger、2 Orchestrator（各 6 consumer）、1 Atomic Worker、1 Console；Kafka launch 12 分区 / dispatch 24 分区 |
| PostgreSQL | 17.11；`synchronous_commit=off`、`wal_compression=pglz`、`max_wal_size=4GB`、`checkpoint_timeout=15min`、`checkpoint_completion_target=0.9`、`pg_stat_statements.track=none` |
| Docker | 8 CPU / 8,319,705,088 bytes，Linux/aarch64，Engine 29.9.3 |
| 宿主 | 8 逻辑 CPU / 16 GiB，Darwin arm64；PG、Kafka、应用与 Gatling 共享同一宿主 |
| 负载 | Atomic SQL 单作业；100 个业务日轮转；`CAPACITY_BIZ_DATE_CARDINALITY=100`；`CAPACITY_MAX_ACTIVE_RUNS_PER_BIZ_DATE=64` |
| 认证 | 本地管理员会话的 `BATCH_CONSOLE_TOKEN` / `BATCH_CONSOLE_CSRF_TOKEN`，仅用于夹具准备 |
| 状态后端 | `s3` / `redis`，与 benchmark profile 一致；使用一次性 cutover id `bench10w-20261204-storage` / `-quota` 完成容器地址切换登记 |

执行前停止宿主 8 个 JVM 应用，并临时停止 SonarQube 与 Kafka UI 释放约 3 GiB 内存；压测结束后恢复。两轮 `PREFLIGHT_ONLY=1` 的宿主 load 采样分别为 3.64–4.45 与 4.61–5.20（load/CPU < 0.75），报告均标记 `standard-baseline-comparable=yes`。

## 2. 轮次 A：200 rps 过载上界

命令（关键参数）：

```bash
RUN_ID=p2-10w-20261204b STORM_TOTAL_REQUESTS=100000 STORM_RPS=200 \
STORM_WAIT_SECONDS=1800 CAPACITY_JOB_TIMEOUT_SECONDS=7200 \
CAPACITY_TENANT_ID=p2capacity RUN_10W_STORM=1 RUN_FAIRNESS=0 \
CAPACITY_BIZ_DATE_CARDINALITY=100 CAPACITY_MAX_ACTIVE_RUNS_PER_BIZ_DATE=64 \
SKIP_AUTO_CLEANUP=1 \
BATCH_CONSOLE_TOKEN=… BATCH_CONSOLE_CSRF_TOKEN=… \
/usr/local/bin/bash load-tests/scripts/run-p2-capacity-profile.sh
```

### 2.1 HTTP 结果

| 指标 | 值 |
|---|---:|
| 尝试总数 | 100,000 |
| HTTP 2xx | 6,539（6.54%） |
| 失败 | 93,461（93.46%） |
| 连接被提前关闭 | 78,058（83.52%） |
| 429 | 13,542（14.49%） |
| 拒绝连接 | 1,861（1.99%） |
| 尝试吞吐 | 199.6 rps |
| 成功吞吐 | 13.05 rps |
| p50 / p75 / p95 / p99 | 81 ms / 15,954 ms / 30,728 ms / 36,013 ms |
| 平均 / 最大 | 8,187 ms / 43,948 ms |

### 2.2 业务结果

- HTTP 2xx 6,539；服务端实际落库根请求 **6,585**，差额 46 个，属于客户端超时后仍完成受理的少量请求（推断，未逐条核对）。
- 子 Job 请求 6,585 个；`trigger_request` 合计 13,170。
- 注入窗口内采样 2,484/2,536 终态，根请求端到端 p95 **536 s**，完成速率 **4.648/s**。
- 注入结束后约 7 分钟补齐到 **6,585 个 `workflow_run` SUCCESS、6,585 个 `job_instance` SUCCESS、0 FAILED**；折算排空速率约 **15.7/s**。
- 结论：过载损失集中在准入/连接层；已接纳请求没有业务失败。

### 2.3 稳定性与资源

- `batch-trigger` RestartCount 0→4；健康检查多次 5 s 超时；容器 `ExitCode=0`、`OOMKilled=false`，未取得可确证的单一根因，按“过载下健康检查/资源压力导致重启”记录。
- 其他容器（双 Orchestrator、Atomic Worker、PG、Kafka）轮内 0 重启。
- PG 压力采样：活跃连接峰值 37、活跃等待 17、`lock_waiters` 0；`xact_commit` 增量 111,812；WAL 增量约 217 MB；数据库增量约 22 MB。
- 宿主 load1 峰值 48.86（运行期诊断值，不用于准入判定）。
- Orchestrator launch 阶段均值（过载）：validation 272–329 ms、prepare 601–643 ms、dispatch 804–892 ms、plan 28–35 ms、resource 85–97 ms、materialize 334–350 ms、transition 201–223 ms。
- Trigger launch 分区 12/12 均被使用，单分区消息增量 397–494，分布均匀。
- Worker claim：batch claim 调用 1,516 次、条目 2,397、有效批 1.58；report 调用 2,102 次。

容量报告：`load-tests/target/p2-capacity-profile-p2-10w-20261204b.md`；Worker 报告：`load-tests/target/control-plane-worker-report-p2-10w-20261204b-10w.md`（生成目录不入库）。

## 3. 轮次 B：25 rps 完整 10 万

命令与轮次 A 相同，改为：

```bash
RUN_ID=p2-10w-20261204c STORM_TOTAL_REQUESTS=100000 STORM_RPS=25 \
STORM_WAIT_SECONDS=3600 CAPACITY_JOB_TIMEOUT_SECONDS=9000 \
CAPACITY_TENANT_ID=p2capacity2
```

### 3.1 HTTP 结果

| 指标 | 值 |
|---|---:|
| 尝试总数 | 100,000 |
| HTTP 2xx | 100,000（100%） |
| 失败 | 0 |
| p50 / p75 / p95 / p99 | 111 ms / 226 ms / 568 ms / 1,048 ms |
| 平均 / 最大 | 183 ms / 6,124 ms |
| 吞吐 | 24.99 rps |

Gatling 断言通过：p95 < 5,000 ms、失败事件 0。

### 3.2 业务结果

注入于 02:04:41 UTC 结束（4,000 s）；在注入结束后的测量窗口内：

| 指标 | workflow_root | child_job |
|---|---:|---:|
| 根请求 / 子 Job 请求 | 100,000 | 22,968 |
| 已关联运行样本 | 22,980 | 22,968 |
| 成功 | 22,876 | 22,876 |
| 失败 | 0 | 0 |
| 非终态 | 104 | 92 |
| 平均排队 | 1,750.98 s | 0 |
| p95 排队 | 3,462.18 s | 0 |
| 平均端到端 | 1,758.94 s | 14.59 s |
| p95 端到端 | 3,460.35 s | 34.75 s |
| 完成窗口 | 4,544.90 s | 4,543.61 s |
| 完成速率 | **5.033/s** | 5.035/s |

- `job_instance`：21,679 个，21,616 SUCCESS、0 FAILED、63 非终态；avg 14.67 s、p95 34.69 s。
- `job_task`：22,248 SUCCESS、43 READY、41 RUNNING；平均领取延迟 9.99 s、p95 26.76 s。
- 注入结束时 Kafka `orchestrator-trigger-launch` lag 约 **79,516**；约 **77,020** 个根请求尚未创建 `workflow_run`（100,000 − 22,980）。
- `workflow_launch_wait=0`，`max_active_runs_per_biz_date=64`，说明业务槽位已不是限制。
- 终态失败为 0；未完成部分是 launch/排队积压，不是业务执行失败。

### 3.3 瓶颈证据

- 12 个 launch consumer（2 × 6）下，实际根运行创建速率 **5.03/s**，对应每次 launch 约 **2.0 s**。
- Orchestrator launch 阶段均值：validation 294–347 ms、prepare 556–602 ms、dispatch 773–851 ms、plan 19–21 ms、resource 58–65 ms、materialize 303–320 ms、transition 220–253 ms；合计约 2.0 s。
- 宿主 load1 峰值 37.38；PG 在持续写入下出现活跃等待与锁等待（离散采样最高 24 个活跃等待、5 个 lock waiters）。
- 增加 consumer 的历史对照（2026-11-21，24/12）任务完成速率 8.91/s，低于 12/6 的 11.43/s；更早的 24/12 对照为 3.3 run/s。并发放大 PG 争用，不能抬升单租户上限。
- Atomic Worker 不是本轮主瓶颈：任务领取延迟约 10 s，但 launch 管线在 Kafka/事务侧已先饱和；历史 100k 运行中 Worker 也处于空闲。

### 3.4 稳定性与可比性

- **Kafka 不稳定**：轮内出现 1 次 broker/controller 不稳定事件（01:51:55 UTC 控制器心跳超时并重新记录 KRaft controller），结束时健康状态 `unhealthy`；重启计数仍为 0。脚本判定 `Stable during profile: no`，本轮结果不能作为干净基线。
- 应用容器：Trigger、双 Orchestrator、Atomic Worker、PG 均 0 新增重启；Trigger 的 4 次重启来自轮次 A，轮次 B 没有新增。
- 本轮 `standard-baseline-comparable=yes` 只表示启动窗口的宿主负载达标，不抵消 Kafka 稳定性门禁失败。

容量报告：`load-tests/target/p2-capacity-profile-p2-10w-20261204c.md`；手工终态证据：`load-tests/target/control-plane-worker-logs/p2-10w-20261204c-10w/after-manual/`（生成目录不入库）。

## 4. 与历史基线比较

| 轮次 | 注入 | 接纳 | launch 速率 | 结论 |
|---|---:|---:|---:|---|
| 2026-11-19 默认槽位 1 | 25 rps | 19,714/19,726 | 4–5.5 run/s | 槽位限制，不可收敛 |
| 2026-11-19 槽位 8 | 25 rps × 4,000 s | 96,093/100,000 | 11.4→4.0 run/s | launch 管线限制；60,943 未 launch |
| 2026-11-21 1,500 请求 | 25 rps × 60 s | 1,500/1,500 | 15.7 任务/s | 突发样本，launch 约 765 ms |
| **2026-12-04 轮次 A** | **200 rps** | **6,585/100,000** | **4.65/s（窗口内）** | **Trigger 连接/健康检查失效** |
| **2026-12-04 轮次 B** | **25 rps × 4,000 s** | **100,000/100,000** | **5.03 run/s** | **launch 事务链路限制；Kafka 不稳定，非干净基线** |

轮次 B 的 64 槽位消除了历史“槽位 8”下的 `workflow_launch_wait` 积压，但 launch 管线仍只有约 5/s，说明当前版本在 8 核单机上的持续上限仍是 launch 事务时长，而不是槽位或准入并发。

## 5. 验收结论

- **PASS（注入与入口）**：轮次 B 的 100,000 请求全部 HTTP 成功、0 KO，p95 568 ms；Trigger 无新增重启。
- **FAIL（业务收敛）**：注入结束时仅 22,876 个根运行完成，约 7.7 万请求仍在 backlog；100,000 请求未在等待窗口内完成业务收敛。
- **FAIL（环境稳定性）**：轮次 B 的 Kafka 控制器不稳定，脚本判定不可比；不能作为干净容量基线。
- **PASS（过载边界证据）**：轮次 A 清楚给出了 200 rps 下 Trigger 的失效模式与已接纳请求的全部成功收敛；可用于确定安全边界。
- **未验证**：目标环境、多宿主、多 Worker 副本、真实业务键分布、文件类 Worker 的 10 万级容量；本轮数字不能写成生产容量承诺。

## 6. 限制与下一步

- 单机共享宿主，PG、Kafka、应用与 Gatling 竞争同一 8 核；运行期 load1 达 37–49，绝对速率只用于同拓扑对照。
- 轮次 A 的 Trigger 重启使其只能作为过载探针；轮次 B 的 Kafka 不稳定使其不能作为干净基线。两轮的 HTTP 与数据库终态证据仍可用于定位瓶颈。
- 轮次 B 的终态等待在注入结束后被人工终止；报告以 4,544.9 s 的完成窗口和终态采样为证据，不声称 100,000 全部完成。
- 下一步优先级：
  1. 在 Kafka 健康恢复后重跑 25 rps 的短窗口（如 10,000 请求），确认 launch 速率与积压斜率可复现。
  2. 在同一 12/6 拓扑做 1,500 请求 A/B，量化 2026-11-22 的统计/绑定/图读取优化；本轮 100k 只用于定位持续瓶颈。
  3. 若要把 25 rps 持续收敛作为目标，需要把 launch 事务压到约 0.4 s 以内，或将 PG/Orchestrator 分到不同宿主、增加 Worker/Orchestrator 容量；单纯增加 consumer 已被历史对照否定。
  4. 生产容量必须在目标拓扑重新建立，不使用本轮本地数字。

## 7. 清理与恢复

- benchmark 应用停止后，将 `orchestrator-trigger-launch` 的 launch topic 消费位点重置到 latest；轮次 B 遗留的约 79,516 条 launch 消息未再被消费。
- 标准清理脚本首次被安全门禁拒绝：仍有 76,174 个 ACCEPTED 请求和 125 个 RUNNING 运行（应用已停止，属于废弃测试状态）。按专用测试租户将其标记为 `GIVE_UP` / `TERMINATED` 后，按 `RUN_ID` 完成 `p2capacity` / `p2capacity2` 清理；`trigger_request`、`workflow_run`、`job_instance`、`workflow_launch_wait` 残留均为 0。
- PostgreSQL 切回 local profile（`synchronous_commit=on`、`wal_compression=off`、`max_wal_size=1GB`、`checkpoint_timeout=5min`），恢复 SonarQube 与 Kafka UI。
- benchmark 镜像已将共享库迁移到 V395，宿主旧运行包为 V386；恢复时按当前 HEAD 清理重编 `build/runtime-jars` 并重启宿主栈，8 个应用 `/actuator/health` 均 UP，Kafka 在负载回落后恢复 `healthy`。
- 恢复后的运行时 WARN 审计仍报告 37 条本地告警（13 expected / 22 unknown / 2 action_required），主要是 Kafka 客户端配置提示与既有 dispatch 渠道探测（`batch-mockserver` 不健康）；不是本轮压测引入的启动失败。
- 临时会话文件与 cutover token 不写入仓库；会话文件在使用后删除。
