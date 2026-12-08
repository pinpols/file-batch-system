# 分布式批量调度架构演进评审 · 2026-12-08

评审基线为后端本地 `main@07e55cdf2`。目标是让更多租户在约定批次窗口内完成可对账的工作，并能解释超窗和恢复。业务方尚未给出生产峰值、批次截止时间和接收方能力。下文的 25 请求/秒是复用历史实验的输入，生产指标待业务与运维共同确定。

## 优先发现

### 1. 高优先级：启动积压发生在 Worker 之前，扩容决策需要根请求的完整分母

12 月 4 日在 `5619131da` 的单宿主 8 核、双 Orchestrator、12 个 launch 消费者、单 Atomic Worker、100 个业务日、每业务日上限 64 槽的试验中，25 请求/秒注入 10 万次，全部收到 HTTP 成功，p95 为 568 ms。后续观测截面有 22,980 个关联根运行，其中 22,876 个成功、104 个未终态，另有 **77,020 个已受理但尚未创建根运行**。根完成速率为 5.033/s。当时容量等待表为零，消费组已有大量积压。Kafka 期间失稳，PG 与应用、发压机共享宿主，最终等待人为结束。这把排查范围缩到受理至建根运行之间，无法区分其中多少时间消耗在 Kafka、进程调度、数据库等待和同步派发。更高一档 200 请求/秒时仅 6,539 次 HTTP 成功，服务端受理 6,585 个根请求，Trigger 重启 4 次。46 个差额的逐请求归因仍未验证。[原始轮次口径与限制](../verifications/load-test-10w-benchmark-2026-12-04.md)

**本轮 PostgreSQL 反例。** 容量 SQL 以已完成样本计算端到端 p95，以有运行记录的样本计算排队 p95。构造 100 个已受理根请求，只有 1 个建运行并在 1 秒完成，其余 99 个已等待 1 小时。当前查询实际返回 `requests=100, samples=1, success=1, non_terminal=0, p95_end_to_end_seconds=1, sample_status=ok`。该标记表示样本可计算。压测脚本另有独立全量终态检查。读报表或接仪表盘时应并列输出受理、未建根、运行中、成功、失败，以及截至业务窗口的完成比例；运行中的队列另看最老年龄。12 月报告的根端到端 p95 3,460 秒仅覆盖有完成时间的样本。[统计 SQL](../../load-tests/sql/p2-run-end-to-end-summary.sql) · [终态检查函数 storm_reached_terminal_state](../../load-tests/scripts/run-p2-capacity-profile.sh)

### 2. 高优先级：一个慢渠道能长期占住回执轮询的整个批次

Dispatch 的 `listPendingReceiptPolls`（XML 第 306 行）从同一查询可见的所有 SENT/PENDING 记录中按投递时间取最早一批。默认批量 50、最大年龄 7 天。调度器逐行同步查渠道回执，未确认的记录可以保留原状态和排序。**本轮在 PostgreSQL 17.11 复现了取数饥饿**：50 条较老记录属于慢租户，第 51 条属于另一个租户且应立即查询；前 50 条继续 PENDING 时，两轮均选中 50 条，第 51 条均未入选。即使第二个渠道早已确认，单靠此轮询路径也读不到回执，直到前排释放或越过年龄窗口。另有条件风险：锁上限 3 分钟，默认单次 HTTP 总超时 30 秒。仅 7 条连续耗满超时就能跨过锁上限，多副本可能重复轮询。已复现范围是选行，实例重叠和真实渠道的延迟尚未演练。轮询发出的是查询；重复业务交付要另取对端证据。[查询](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) · [轮询与 ACK](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java) · [参数](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/config/DispatchReceiptPollProperties.java)

建议先验证按下次可查时间领取、未确认后退避并轮转，限制每渠道在途查询，并为单轮设置时间预算。多实例领取要有期限与确认条件，网络调用应在数据库事务外。可复用现有 Outbox 对短事务领取的做法；PostgreSQL 说明了队列消费者使用 `SKIP LOCKED` 的适用范围，它自身不提供公平性。验收用慢渠道持续 PENDING 加快渠道持续到达，跨两个副本，断言快渠道在约定窗口内被查到、到期任务可再领、业务确认只生效一次。[Trigger 领取 SQL](../../batch-trigger/src/main/resources/mapper/TriggerOutboxEventMapper.xml) · [PostgreSQL 17 SELECT](https://www.postgresql.org/docs/17/sql-select.html)

### 3. 高优先级设计实验：Kafka 消费者的占用时间包含首批 DAG 节点派发

`TriggerLaunchConsumer.consume` 第 148–155 行同步调用 launch 后确认消息。根启动先验证持久化请求身份，准备根运行，再在 `completeWorkflowLaunch` 执行首节点派发，随后更新请求受理状态。`dispatchInitialNodes` 第 712 行按顺序调用各首节点的派发，最后处理未命中分支及终态。一次消费者占用可包含多个事务。宽 DAG 和慢子 Job 可能延长随后请求的等待，影响大小需用真实图宽验证。已有准入优化会在同一事务内复用一份节点与边；快照仍逐 JOB 节点解析版本并写入完整执行定义。缓存命中、快照字节数、序列化和 WAL 成本应分别测量。[消费者](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/trigger/TriggerLaunchConsumer.java) · [根启动、事务和快照](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowRunLaunchService.java)

保留当前同步路径作为对照。若阶段计时确认首派发占主导，候选设计是在根准入事务里同时持久化首派发意图，提交后即可确认输入，由有界执行池按冻结快照推进。优先复用现有 Outbox、节点身份和恢复机制。收益是把接收并发与派发并发分开管理；代价是增加持久化写入、积压位置和一次交接。若只改善消费 lag、根终态速率和排空时间无改善，则放弃此拆分。语义需先约定：LAUNCHED 的可见时点、START 半途崩溃、暂停后仍在途的派发、重投和部分成功的扇出。禁止同一运行同时由两条路径执行。

### 4. 中优先级：入口、Relay 和 Worker 各能限流，跨层公平性仍须按租户和业务日验证

Trigger 的 API 自适应并发依据本地请求耗时调整，Relay 的可选自适应发布依据消费组 lag 调整本进程速率，两项在基础配置均默认关闭。Worker 能按本地许可暂停消费，共享池回退受平台和租户策略控制。各机制观测的队列和工作单位不同。例如 Relay 减速时 Kafka lag 可以下降，而更早受理的请求仍在 Trigger Outbox 等待。12 月持续轮次是单租户 Atomic，未测试一个租户批量补跑时另一租户的正常日终能否按时完成。[入口准入](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/config/TriggerApiAdmissionGuard.java) · [Relay 调速](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/application/TriggerOutboxReleaseGovernor.java) · [配置](../../batch-trigger/src/main/resources/application.yml) · [共享回退](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/SharedWorkerFallbackPolicy.java)

候选是按正常批、补跑和恢复分别观测每租户最老等待、可用槽位、排空时间与截止时间。先对比已有租户配额、专属／共享池在混合负载下的表现。若小租户持续超窗，再试有界准入预算和可回收的保留份额；给恢复流量保留进度，避免过载后无法排空。容量不足时入口能否拒绝正常触发、补跑最多等待多久，是业务决策。不可把积压从 Kafka 移回数据库就计作吞吐改善。

## 目标架构与取舍

| 职责 | 已有能力及应保留的语义 | 演进决策与关闭条件 |
|---|---|---|
| 时间触发与业务日 | Quartz JDBC、持久化请求、misfire 恢复；租户时区、计划时间和补跑业务日有不同含义 | 保留 Quartz。单独测准点偏移、misfire 和 QRTZ 锁等待。时间轮提案已撤销；仅在定时触发自身出现可复现超窗时重开选型。[ADR-033](../architecture/adr/ADR-033-quartz-to-wheel-scheduler.md) |
| Workflow 与 DAG | Orchestrator 持有运行状态；依赖、冻结版本、已跳过分支、ALL/ANY/N_OF 汇合及业务日围栏决定可运行集合 | 新派发路径先影子计算“应推进哪些节点”并同旧路径对账，包含跨日依赖、补跑、跳批、重复及迟到事件。候选路径独立计量资源消耗。[依赖与汇合](../architecture/workflow-dependency-guide.md) |
| 一致性与发布 | PostgreSQL 状态、Outbox、Kafka、CLAIM、租约、REPORT 分担不同故障边界；结果版本按租户业务键加锁、判重、选生效版本 | 保留业务键内必要顺序；分别测单热键和分散键的获锁等待、持锁至提交时间。要求同实例唯一版本、旧 invocation 无法完成新尝试。[版本写入](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/version/ResultVersionWriter.java) · [Outbox 架构](../architecture/outbox-architecture.md) |
| 执行与恢复 | Import/Export 对账输入输出与检查点，Process 对账水位和业务写入，Dispatch 对账远端接收，Atomic 依赖执行器的可重试合同 | 分别按行/s、字节/s、确认交付/s、根完成/s 核算。Worker 在外部成功后、REPORT 前退出时，优先按原身份查证并补报；不可查证的非幂等渠道进入人工核对。多副本、混版 SDK、PITR 后重放需在目标拓扑验明。[五类 Worker 恢复矩阵](../plans/worker-design-remediation-plan-2026-11-22.md) |
| 运维与租户隔离 | 业务状态可关联请求、根运行、任务与回执；已有压测脚本、独立终态检查及恢复/通知验收场景 | 分别核对队列年龄、窗口完成率、文件控制总数与最终回执；告警要验证接收、去重与解除。每轮将环境故障、手工中断及未完成工作计入结果。[场景 A20、A23、A30](../plans/full-scenario-acceptance-plan-2026-12-04.md) |
| 控制面扩展 | 当前按租户组整库分片评估为 No-Go，单个大租户仍落在一片 | 多租户总负载、主库存储或备份窗口触及原评估阈值时再考虑按租户组独立部署。要求路由归属、旧写者隔离、在途消息去向、单片恢复与租户级对账。热点集中在一个业务键时，先查该键的串行区段。[既有分片决策及阈值](../plans/control-plane-sharding-assessment-2026-11-19.md) |

## 实验顺序与退出标准

1. **建立可比较的基线。** 复用现有 1,500 个请求、25 请求/s、12 分区、每副本 6 consumer、64 槽、100 个业务键的 A/B。固定镜像 SHA、持久化等级、拓扑、热身与数据集，比较方案时一次改一个因素。观察从注入到排空全过程，将受理、未建运行、在途、终态和失败原因对齐；任一预期根缺失或环境失稳，保留诊断数据并撤销容量判定。[容量待办](../plans/todo-master.md#结构瓶颈需业务或容量决策)
2. **用实验决定优化位置。** 分别改变首层扇出宽度、业务键基数、租户偏斜和执行器类型。记录消费者占用、各事务墙钟、JDBC 实际往返、锁等待、WAL/完成根、快照字节、各队列最老年龄、终态速率与排空时间。12 个消费者若要长期处理 25 个根/s，按每根占一个消费者估算，平均总占用预算约 480 ms，且需留出余量；这是诊断预算，无法代替目标环境测量。历史 12/6 与 24/12 的 11.43 对 8.91 是任务/s，不能直接与 12 月的根运行/s 相除。[历史对照](backend-capacity-analysis-2026-11-22.md)
3. **在同样的正确性要求下比较候选。** 先解决回执取数饥饿并验证业务窗口，再按测量决定是否将首派发异步化。长稳态期间已受理未完成量不持续增长，停止注入后在约定窗口排空，小租户满足独立截止时间；重投、失租和崩溃后根、子节点、有效结果及外部交付逐项对账。分别报告 HTTP 受理率、业务完成率及条件延迟分位数。文件工作负载增加行数、字节、哈希或接收方回执。
4. **满足门槛才迁移。** 优先单租户小流量灰度，运行创建时固定执行路径；撤回时停止新路径接纳新根，排空或接管原路径在途意图后再关闭。冻结版本、旧 SDK、业务日结算、通知与重放审批全部通过才放量。按租户分片另行决策，本轮未形成采用新调度引擎或拆库的 ADR。

## 代码复现（可重复测试）

以下用例把上一轮的一次性 `psql` 会话固化为可重复执行的测试。2026-12-08 整改已修复其中两项，用例相应改为守护修复后的行为（详见[整改方案](../plans/distributed-batch-remediation-2026-12-08.md)），不再断言缺陷存在。

| 复现对象 | 用例 | 断言要点 |
|---|---|---|
| 回执取数饥饿 | `batch-worker/dispatch/.../FileDispatchReceiptPollStarvationIntegrationTest` | 50 条慢租户记录持续 PENDING 时，快租户第 51 条连续两轮不被选中；limit 放宽到 51 才可见；前排释放后立即可见 |
| 容量统计误读 | `batch-orchestrator/.../EndToEndSummarySqlIntegrationTest` 新增用例 | 100 个已受理、仅 1 个完成样本时返回 `requests=100`、`samples=1`、`non_terminal=0`、`p95_end_to_end_seconds=1`、`sample_status=ok`，业务完成率仅 1% |
| 宽 DAG 启动 | `batch-orchestrator/.../LaunchInitialDispatchCostIntegrationTest` | V396 后 32 路长编码、127/128/129 边界与同请求重投均成功，冷热列均为 TEXT；同用例继续测首层宽度 1/8/32 的单次启动墙钟 |

执行命令（PostgreSQL 17.11 容器，Docker 可用时自动启动）：

```
./mvnw -pl batch-worker/dispatch -Dtest=FileDispatchReceiptPollStarvationIntegrationTest test
./mvnw -pl batch-orchestrator -Dtest=EndToEndSummarySqlIntegrationTest test
./mvnw -pl batch-orchestrator -Dtest=LaunchInitialDispatchCostIntegrationTest test
```

2026-12-08 本地实测：三项用例全部通过（1 + 3 + 2 个用例）；同一轮内宽度 1/8/32 的启动墙钟分别约 0.39/1.30/2.68 s（另一轮 0.57/1.07/3.15 s）。墙钟是同一宿主容器内的相对值，只用于判断"首派发是否占主导"，不能替代生产测量。

复现过程中新发现并已修复一条失败路径：`workflow_run.current_node_code` 原为 `varchar(128)`，启动时写入"全部首节点编码的逗号拼接"，32 个 `FANOUT_NODE_i` 拼接约 447 字符会让根启动抛 `DataIntegrityViolationException` 并回滚。V396 已将热表与归档镜像扩为 TEXT，边界与重投由 `LaunchInitialDispatchCostIntegrationTest` 守护。

代码复现未覆盖：Kafka 消费者真实占用（本测试只测 `launch` 调用本身）、多副本重复领取、慢渠道真实确认时延、跨租户公平性压测。

## 证据边界

本轮以 `git status --short --branch`、`git rev-parse HEAD`、源码与 Mapper/调用方交叉读取确认基线。原始两项最小反例使用 `docker run --pull never --rm -i --network none --user postgres --tmpfs /tmp:rw,mode=1777` 和本机缓存的 `postgres:17.11`，在独立数据库用 `psql -v ON_ERROR_STOP=1` 执行实际查询。回执查询来自 XML 解码并绑定 SENT/PENDING、604800 秒、50 条；根统计使用仓库 SQL，限定测试租户、单个业务日和请求前缀。前者验证连续两次选集，后者验证未完成样本的统计口径。服务级并发与恢复演练、压测或生产采样仍未在目标环境执行；本轮新增的三项 Java 用例属于容器内相对测量与 SQL 行为复现，不能替代上述验证。历史数字按原构建列示；上述目标设计均待实验和业务裁定。
