# 分布式批量调度整改代码复核 · 2026-12-08

基线为本地 `main@07e55cdf2` 及 12 月 8 日工作区。范围为 BF-20261208-01 至 03 的 Dispatch 回执、容量统计、宽 DAG 与三份迁移，含各自测试、归档和调用方。建议先解决回执串单，再签收回执轮询和容量报告。[整改方案](../plans/distributed-batch-remediation-2026-12-08.md)

## 业务与性能问题

1. **P1 · BF-20261208-01。重发后，旧回执可以确认新投递。** `beginAttempt`、授权重发与 `markSent` 都没有清理旧领取标识、到期时间和退避状态。异步 ACK 只匹配旧领取标识与当前 SENT，既没有校验发起查询时的外部请求号，也没有校验投递代次。真实 PostgreSQL 17.11 逐条执行现有 Mapper 中的领取 → 补偿 → 重试 → 标记 SENT → 旧 ACK，最后一条写入 1 行，新投递保存成 `dispatch_attempt=2, external_request_id=request-B, dispatch_status=ACKED, receipt_code=receipt-A`。这样会把尚未确认的新请求标记完成，调度器还会在成功回写后更新文件状态。建议新投递开始时重置轮询状态，ACK 与改期都核对当前投递代次、外部请求号和领取标识。补三个用例：重发换请求号、重发复用请求号、同步 ACK 正常收尾。[状态更新及领取 SQL](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) · [ACK 后文件状态](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java)
2. **P2 · BF-20261208-02。容量汇总把终态拒绝当作积压，并漏掉未创建实例的旧 Job 入口。** 根请求 CTE 没有读取请求状态，无根运行一律归为 `not_admitted`。Orchestrator 确实会向未建根请求写入 REJECTED。保留的 direct_job_root 分组通过内连接找实例，尚未建实例的请求从分母消失。`RECONCILED` 只在相同合并结果内重数，同一分母漏行时仍显示成立。隔离 PostgreSQL 复现：Workflow 一成功一拒绝，输出 failed=0、not_admitted=1；旧 Job 一成功一已受理未建实例，却输出 requests=1、success_rate=100%。未配置截止时间时还会输出 window_success_rate=0 与 NOT_EVALUATED，应改为无结果。建议用独立受理清单作分母、按请求和运行的终态分类，保留旧入口的待处理行，并加入以上反例。[容量 SQL](../../load-tests/sql/p2-run-end-to-end-summary.sql) · [根请求拒绝路径](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowRunLaunchService.java)
3. **P2 · BF-20261208-01。单轮预算只在领取前检查，领取后整批继续执行。** 按默认 120 秒预算、30 秒调用超时、每次领取 4 行，若首批在第 119 秒结束，下一批仍会再领 4 行并逐条调用，理论本轮可接近 239 秒，超过全局 180 秒排他期限。领取上限也没有使用可配置的行级租约计算，租约调短时后排还未发出查询，便可能变为可领取。源代码确认，未运行多副本超时演练。建议按剩余预算与行级租约动态限制领取，停止时按本轮标识释放未开始记录。用可控时间做边界测试，再做双副本验证。[轮询循环](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java)
4. **P2 · BF-20261208-01。待查索引与领取的首排序表达式不同。** V398 首列是原始 `receipt_poll_due_at`，选择 SQL 首项按 `coalesce(receipt_poll_due_at, dispatched_at)` 排序。真实 PostgreSQL 17.11 的 10,000 条历史 PENDING 小样本中，即使每次只领 4 条，执行计划仍是 Seq Scan → Sort → LockRows → Limit。样本用于说明该索引没有提供该排序，生产计划和成本需另测。建议让排序表达式与索引对齐，或统一存储首次待查时刻并按该列排序，用历史待查、混合退避和活跃领取三种数据分布校验。[领取查询](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) · [V398](../../db/migration/V398__dispatch_receipt_poll_due_index.sql)

## 测试与代码约定

- 宽 DAG 的热表、归档表均已扩列。记录中的三项集成测试覆盖首节点派发、长度边界和重投单根。源代码核对归档 INSERT/SELECT 均传递完整编码。尚缺长编码真实归档回读和全部节点完成后的 Join 终态用例。耗时测试用单次墙钟比较 32 和 1 个节点，仍可能受冷启动、连接池和宿主调度波动影响。建议业务回归只断言派发完整性，耗时比较单独用容量实验。[宽 DAG 测试](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/LaunchInitialDispatchCostIntegrationTest.java) · [归档 Mapper](../../batch-orchestrator/src/main/resources/mapper/SuccessInstanceArchiveMapper.xml)
- `claimPendingReceiptPolls` 有六个 Mapper 参数，超出 §1.3 阈值。该语句用 `<select>` 执行 UPDATE RETURNING，但未声明同仓领取 Mapper 已使用的 `affectData="true"` 和 `flushCache="true"`。现有独立 Session 用自动提交执行，未覆盖默认非自动提交和同会话缓存路径。建议封装领取参数并按写入语句声明，测试真实会话的提交边界。[Mapper 接口](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/mapper/FileDispatchMapper.java) · [既有领取写法](../../batch-orchestrator/src/main/resources/mapper/WorkflowLaunchWaitMapper.xml)

## 验证记录

从实际 XML 抽取并绑定五条回执语句，复用仓库容量 SQL 和 V398。在无网络、临时文件系统的 `postgres:17.11` 容器内用 `psql -v ON_ERROR_STOP=1` 完成两组行为复现和一组 EXPLAIN。当前工作区既有 Surefire 报告记录池内调度单测 12、回执集成 1、领取 Mapper 集成 2、端到端统计集成 5、宽 DAG 集成 3 均通过，本轮直接核对了报告。本轮另执行 `git diff --check`、`bash -n load-tests/scripts/run-p2-capacity-profile.sh`、环境变量治理、数据库注释覆盖和脚本治理，均通过。多副本恢复、生产规模锁时延与容量 A/B 尚无本轮运行证据。

## 整改回应（2026-12-08）

四项发现已修复并补反例用例，宽 DAG 的两项剩余验收仍在目标环境待做。

- **P1 回执串单**：`beginAttempt`、`beginVerifiedExternalOutcomeAttempt`、`markSent`、`markCompensated`、`markFailed` 均清空领取标识、到期时间与退避计数；`markSent` 同时把下次可查时间重置为当前时刻。异步 ACK 与改期在原有租户/文件/渠道条件外，增加 `external_request_id is not distinct from ?`、`dispatch_attempt = ?` 与领取标识 CAS。新增用例覆盖重发换请求号、重发复用请求号（由投递代次挡住）与同步 ACK 正常收尾。
- **P2 容量报表**：根请求读取 `request_status`，无根运行时 REJECTED 归入 `rejected`；`child_job` 与 `direct_job_root` 改为 LEFT JOIN 实例并按请求状态分类，已受理未建实例的旧 Job 入口不再从分母消失；对账式加入 `rejected`；未配置截止时间时 `window_success` 与 `window_success_rate` 返回 NULL。新增拒绝分类与旧入口未建实例两个反例。
- **P2 预算与租约**：领取前按「剩余预算 ≥ 本批最坏耗时」判断，预算预留一次调用余量；租约取配置值与「批大小 × 单次总超时 + 5 秒」的较大者；停机时按本轮标识释放未开始查询的行。新增预算不足不领取、租约覆盖整批、停机释放三个单测。
- **P2 索引与排序**：V397 把历史待查行 `receipt_poll_due_at` 回填为投递时间，领取排序改为 `receipt_poll_due_at ASC NULLS FIRST, dispatched_at, ...`，V398 索引同序声明。排序与索引表达式一致，历史/混跑的空值行走 NULLS FIRST 立即可领。
- **测试与约定**：领取语句改为单参数对象，声明 `affectData="true" flushCache="true"`；同步补充 Mapper 集成与调度单测。

本轮验证：`FileDispatchReceiptPollClaimIntegrationTest` 5 例、`DispatchReceiptPollSchedulerTest` 15 例、dispatch 全模块 303 例、`EndToEndSummarySqlIntegrationTest` 7 例、宽 DAG 与 SQL 一致性各 3/1 例均通过；迁移、格式、测试约定与文档门禁通过。生产规模锁时延、双副本超时演练与真实容量 A/B 仍无运行证据。

## 第二轮独立复核（2026-12-08）

基线仍为 `main@07e55cdf2`，工作区已包含上述整改回应的实现。复测使用最新 Mapper、容量 SQL 和迁移，采用无网络临时 PostgreSQL 17.11 与 `psql -X -v ON_ERROR_STOP=1`。

### 已复测的原问题

- 回执领取后补偿再重发。先换外部请求号，再复用外部请求号，两次旧 ACK 均更新 0 行。当前代次 ACK 更新 1 行，保存到第 3 次投递。
- 上轮容量样本中的 REJECTED 已单独计数，旧 Job 入口无实例的请求保留在分母，未配置截止时间的窗口结果为空。
- 应用 V397 后用 10,000 条历史待查记录比较执行计划。V398 可支持当前排序，领取查询为 Limit → LockRows → Index Scan，未出现显式 Sort。实际负载选择仍需用目标数据验证。
- 预算改为领取前检查剩余时间。这个改动已挡住上轮“剩很少时间还领整批”的路径，下面另有配置边界。

### 仍待处理

1. **P1 · V397 的历史更新全程持有热表独占锁。** 同一迁移事务先 `ALTER TABLE batch.file_dispatch_record`，随后对所有 SENT/PENDING 一次性回填，且无投递年龄过滤和批量上限。用 PostgreSQL 17.11 执行 V397，在回填 10,000 行后、提交前查询 `pg_locks`，可见目标表仍持有 `AccessExclusiveLock`。生产阻塞时长随表扫描、更新行数及已有事务而变，尚未测量。当前查询已经支持 NULL 待查时间，可把历史回填移出 DDL 事务。若需要规范化历史行，采用有界、可续跑的批次并验证同时写入。[V397](../../db/migration/V397__dispatch_receipt_poll_claim.sql)
2. **P2 · 回执和文件状态可停在两个不同的结果。** 调度器先单独写分发记录 ACKED，再调用文件状态更新；后者可明确抛出状态冲突，进程退出也可发生在两次写入之间。轮询筛选 SENT/PENDING，补写失败后当前路径不会再次选中 ACKED。隔离 SQL 验证 ACK 提交后再次领取是 0 行，真实服务提交间隙尚未演练。建议把确认与文件状态推进放在同一事务内，保留合法状态冲突的处理，或者持久化可重试的状态补写意图。验收要在两次更新之间注入一次失败，同时断言没有重发业务文件。[回执确认顺序](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java) · [文件状态 CAS](../../batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/infrastructure/PlatformFileRecordRepository.java)
3. **P2 · 容量 SQL 仍把终态归入积压。** 无根的 GIVE_UP、DUPLICATE 会返回 not_admitted，旧 Job 和子 Job 的 SUCCESS_DRY_RUN、FAILED_DRY_RUN 被归为 non_terminal。此处发生的是计数和窗口口径错误。实际 SQL 样本中两条已终止请求都计入未建根，最老等待变成 172800 秒；两条演练终态都计入运行中，而完成样本覆盖率已把二者算入。按各入口的有效终态定义补齐分类，并给旧入口、子 Job 和窗口口径建立覆盖。[统计分类](../../load-tests/sql/p2-run-end-to-end-summary.sql)
4. **P2 · 可配置轮询预算没有受全局锁期限约束。** ShedLock 固定三分钟，round-budget-millis 从配置直接进入调度循环。例如预算 240 秒、单次总超时 30 秒、领取 4 行，在首批处理耗时约 110 秒时，还可再领取 4 行并执行至约 230 秒。反方向，预算小于单次总超时时，调度器每轮都会在领取前返回，服务仍正常启动。代码确认，未运行多副本时间演练。建议校验超时、预算与锁期限的关系，或采用同一有效时限，并以可控时钟测上下边界。[轮询时间控制](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java)

宽 DAG 的三项现有集成报告仍覆盖首派发、长值保存和重投单根。归档读回、全分支完成后的 Join 终态、真实容量及多副本故障恢复尚无新增运行证据。

## 第二轮整改回应（2026-12-08）

- **P1 迁移锁**：V397 删除历史回填 UPDATE，只保留列/注释变更与归档镜像增列；领取 SQL 已支持 `receipt_poll_due_at IS NULL`（`NULLS FIRST` 排序且立即可领），历史行在首次领取后由改期写入实际时间。结构迁移不再更新热表数据，恢复短时元数据锁。
- **P2 ACK 与文件状态**：`recordAcknowledgement` 把分发记录 ACK 与文件状态推进放入同一 `TransactionTemplate`（平台事务管理器）。文件更新抛错时 ACK 回滚，记录仍为 SENT/PENDING，下一轮可重新领取；新增集成用例用非法状态迁移制造失败，断言回滚后仍可重领并最终同时达到 ACKED/DISPATCHED。
- **P2 容量终态**：无根请求的 `REJECTED`/`GIVE_UP`/`DUPLICATE` 归入 `rejected`，`FORWARD_FAILED` 归入 `failed`；旧 Job 与子 Job 入口的 `SUCCESS_DRY_RUN`/`FAILED_DRY_RUN` 归入成功/失败，实例缺失时同样按请求状态分类。新增放弃/重复与演练终态两个反例。
- **P2 轮询预算**：新增有效预算 `min(max(配置, 单次超时+5s), 150s)`——上限给 180 秒排他锁留 30 秒余量，下限保证预算短于单次超时时仍领取一行；配置超限时记录告警。新增上下边界单测。
- **验证**：dispatch 全模块 305 例、容量统计 9 例、宽 DAG 3 例、SQL 一致性 1 例通过；迁移、格式、测试约定与文档门禁通过。
- **未覆盖**：真实服务提交间隙的故障注入、多副本时间边界演练、生产规模锁等待、归档读回与 Join 终态、真实容量 A/B。

## 第三轮独立复核（2026-12-08）

基线为 `main@07e55cdf2` 及含第二轮整改的工作区。本轮在断网的 PostgreSQL 17.11 临时容器中，使用 `psql -X -v ON_ERROR_STOP=1` 重跑现有回执 SQL、容量统计、V397 和 V398，并对实际领取语句做参数化执行计划对照。

### 上轮问题复测

- V397 当前只有结构与注释变化。10,000 条历史待查记录的待查时间仍为空，没有触发历史回填。DDL 在事务提交前仍持有正常的独占锁，生产锁等待时长尚未演练。
- 两次重发的旧 ACK 再次验证更新 0 行，当前代次 ACK 更新 1 行。Spring 回执集成报告有两项通过，其中新增用例让文件状态写入抛错，验证 ACK 回滚并在重领后同时成功。对照代码确认两次写入都在平台事务内。本轮直接核对报告和测试源码。
- 修正后的 SQL 将 REJECTED、GIVE_UP、DUPLICATE 单独计数，演练成功和失败进入相应终态。加入独立样例后，仍有下述 FORWARD_FAILED 兼容边界。
- 普通配置下的预算上下限已改正。已有单测验证设置 240 秒预算、单次 30 秒时取 150 秒，预算短于调用超时时会领取一行。单次调用超限本身仍可放开上限。

### 第三轮发现

1. **P2 · 调用超时仍能抬高预算硬上限。** `effectiveBudgetMillis` 使用 `max(150000, perCallMillis + 5000)` 计算上限。配置中允许将调用超时设为 200 秒，当前公式返回 205 秒，调度器能在 180 秒 ShedLock 排他期限内发起一个可跨过期限的调用。已有测试只覆盖调用超时 30 秒时的预算输入。建议对启用的轮询配置校验正数的单次超时及其与锁期限的关系，覆盖超长值和零值，后者在 HTTP 客户端表示禁用总超时。代码确认，未运行双副本超时演练。[预算计算](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/DispatchReceiptPollScheduler.java)
2. **P2 · 领取改用通用执行计划时退化为全表扫描。** V398 的部分索引谓词是固定 `SENT/PENDING`，而当前 Mapper 把两个状态作为预备语句参数。用 10,000 条历史待查记录对同一 UPDATE 执行 EXPLAIN，`force_custom_plan` 使用 V398 和主键索引，`force_generic_plan` 使用两个 Seq Scan、Sort 和 Hash Semi Join，尽管实际只请求 4 行。生产连接是否切换到该计划取决于驱动与 PostgreSQL，尚未实测。状态在此操作是固定业务口径，可在 SQL 固定常量，只绑定时间、限额和领取信息，再对照两类计划。[领取 Mapper](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) · [V398 索引](../../db/migration/V398__dispatch_receipt_poll_due_index.sql)
3. **P2 · 兼容数据中的 FORWARD_FAILED 被提前当作终态。** 在同一批增加一条无根的 FORWARD_FAILED 后，汇总将它计入 failed=1，并排除最老等待。现有状态模型、监控查询和保留规则仍把它视为可恢复。当前 Kafka 主链无该状态的新写入路径，影响限定于旧数据或兼容夹具。建议在尚未停止重试的口径下保留待处理，和 GIVE_UP 区分，补一条 FORWARD_FAILED 与 GIVE_UP 并存的统计验收。[容量 SQL](../../load-tests/sql/p2-run-end-to-end-summary.sql) · [状态模型](../design/status-state-machines.md) · [监控查询](../../batch-orchestrator/src/main/resources/mapper/JobMonitoringMapper.xml)
4. **P3 · ACK 回滚时成功计数仍增加。** 事务中新旧状态会一起回滚，但 `FileDispatchRepository.markReceiptPollAcked` 在事务提交前递增 `dispatch.receipt.total`。已有集成用例的第一次故障会走到该位置，下一次成功会再计数。调度器自己的 `batch.dispatch.receipt.poll.successes` 在事务返回后增加，二者可能对同一业务确认给出 2 和 1。建议将异步回执成功计数移到提交后，用“先回滚、再成功一次”同时验数据库与计数。[回执指标](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/FileDispatchRepository.java)

本轮核对的既有 Surefire 报告为回执调度 16 例、回执集成 2 例、领取 Mapper 5 例、容量汇总 9 例、宽 DAG 3 例，均记录零失败和跳过。独立新增证据为上述容器 SQL 复测。生产计划、双副本时间边界及宽 DAG 冷归档和 Join 主链仍待验证。

## 第三轮整改回应（2026-12-08）

- **P2 调用超时抬升预算**：单次 HTTP 总超时新增 1s–120s 限幅（`effectiveCallTimeoutMillis`），HTTP 客户端与预算计算都使用限幅后的值；预算上限固定 150s，不再随调用超时放大。超长/零超时都会告警并落到安全值。新增边界单测覆盖 200s、0s 与常规上下限。
- **P2 通用计划丢失部分索引**：领取 SQL 的状态条件改为常量 `'SENT'`/`'PENDING'`（与 `FileDispatchStatus`/`FileReceiptStatus` 对应），使部分索引谓词在通用计划下仍可匹配；状态参数从领取参数对象移除。生产连接实际计划仍需目标环境复核，作为剩余验收项。
- **P2 FORWARD_FAILED 提前终态**：无根/无实例的 `FORWARD_FAILED` 改回可恢复等待（`non_terminal`），重新计入最老等待，不再算作失败。新增用例断言它进入 pending 而非 failed。
- **P3 回滚也计成功**：`markReceiptPollAcked` 不再在事务内递增 `dispatch.receipt.total`；仓储新增 `recordAcknowledgedReceipt()`，由调度器在事务提交成功后调用。集成用例断言回滚后计数不变、成功重试后只 +1。
- **验证**：dispatch 全模块 305 例、容量统计 10 例、宽 DAG 3 例、SQL 一致性 1 例通过；迁移、格式、测试约定与文档门禁通过。
- **仍未覆盖**：生产连接的领取计划采样、真实服务故障注入、多副本时间边界、生产锁等待、归档读回与 Join 终态、真实容量 A/B。

### 第三轮整改定向验证

核对当前源码与 Surefire 报告，单次调用超时上限、FORWARD_FAILED 可恢复状态和 ACK 提交后计数三项已修，调度单测 16 例、回执集成 2 例和容量统计集成 10 例无失败或跳过。另在隔离 PostgreSQL 17.11 用实际 Mapper 提取的预备语句执行 EXPLAIN ANALYZE。强制通用计划、10,001 行、领取 4 行时，内层领取已使用 V398 且无需排序，外层 UPDATE 仍以 Hash Semi Join 顺序扫描全部 10,001 行。领取索引问题已修，整条 UPDATE 的通用计划仍有全表扫描，需另行关闭。

## 第四轮整改回应（2026-12-08）

- **通用计划外层全表扫描**：领取改为同一事务内两步：`selectReceiptPollCandidateIds` 按 V398 部分索引顺序取候选并 `FOR UPDATE SKIP LOCKED`，`claimReceiptPollByIds` 按主键回写领取标识。不再使用 `UPDATE ... WHERE id IN (子查询)`，外层只探测少量主键。
- **验证**：新增强制通用计划的 Mapper 集成用例，用 MyBatis 实际 SQL 生成 `PREPARE`，在 10,000 条待查 + 1 条已领取样本上执行 `EXPLAIN`；候选查询走 `idx_file_dispatch_record_receipt_poll_due`，按主键回写无 `Seq Scan on file_dispatch_record`。
- **验证结果**：dispatch 全模块 306 例、容量统计 10 例、宽 DAG 3 例、SQL 一致性 1 例通过；迁移、格式、测试约定与文档门禁通过。
- **仍未覆盖**：生产连接下的真实计划采样、真实服务故障注入、多副本时间边界、生产锁等待、归档读回与 Join 终态、真实容量 A/B。

## PR 前系统约定与代码规范复核（2026-12-08）

远端及本地 `main` 同为 `07e55cdf2`。第四轮的两步领取已补强制通用计划测试。当前差异未触及任务 Outbox/Kafka、业务日和对外 API。回执确认保留租户、文件、渠道、外部请求号、投递代次和领取标识条件，ACK 与文件状态同事务，HTTP 调用不进入确认事务。V396 同时修改冷热表，V397 保留历史空值兼容，V398 并发建索引；没有改写已发布迁移。发布仍须遵守整改方案的停旧轮询器、启新轮询器和回退顺序。

### 独立发现

1. **P2 · 容量对账列不能识别重复分母。** `request_reconciliation` 用同一个 JOIN 结果的行数与自身状态分组总和比较。当前 CASE 已覆盖所有输出状态，出现同一请求多条实例时仍会绿。PostgreSQL 17.11 最小样本保留同租户请求外键及按代次去重约束，给一个请求两次实例，真实 SQL 输出 `requests=2, success_rate=0.5, request_reconciliation=RECONCILED`，独立请求数为 1。该验证不主张新主链会创建这个样本。作为兼容旧入口的对账承诺，按独立请求集合核对分母，明确多实例采用关联的当前实例或告警，并补回归。[容量汇总](../../load-tests/sql/p2-run-end-to-end-summary.sql) · [同租户请求外键](../../db/migration/V300__enforce_job_instance_trigger_request_tenant.sql)
2. **P2 · 两步领取的事务约束还可从公开构造器绕过。** 生产 Spring 构造器注入平台事务管理器，但另两个构造器允许同一领取方法绕过事务。新增 Mapper 用例从自动提交会话调用这个路径，验证的是顺序行为和查询计划。该用例无法证明两个生产领取者同时竞争时，候选锁一直持有到更新，也无法证明更新失败时完整回滚。应让两步领取只有显式事务入口，并用两个真实事务断言同一条只被成功领取一次，同时覆盖领取更新失败后的再领。[领取事务入口](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/FileDispatchRepository.java) · [Mapper 集成用例](../../batch-worker/dispatch/src/test/java/io/github/pinpols/batch/worker/dispatchs/mapper/FileDispatchReceiptPollClaimIntegrationTest.java)
3. **代码规范 · 两个仓储方法超出参数硬上限。** 新增 `markReceiptPollAcked`、`deferReceiptPoll` 分别有 7、8 个位置参数，违反编码规范 §1/§1.3。Mapper 已采用参数对象，仓储调用处还应按一条回执的身份和处理参数表达。另有宽 DAG 测试将单次墙钟大小关系用于断言，在宿主资源抖动时可能失稳，建议只以业务派发完整性决定测试通过，把耗时用于实验。[参数规范](../coding-conventions.md) · [仓储](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/FileDispatchRepository.java) · [宽 DAG 测试](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/LaunchInitialDispatchCostIntegrationTest.java)
4. **交付规范 · 生产变更缺根 Changelog 和本轮代码量快照。** 通用 changelog 门禁记录通过，因为工作区已修改 `docs/changelog.md`。Git PR 工作流另要求迁移及生产行为变更在根 `CHANGELOG.md` 的 Unreleased 维护，当前没有这批 V396–V398 的条目。直接执行 `python3.12 scripts/ci/check-loc-snapshot.py` 失败。当前有未跟踪源码，最终快照由正常提交钩子按候选暂存树生成。提交时复核 Java 可读性清单并运行正式 PR 门禁。[交付流程](../../.agents/skills/git-pr-workflow/SKILL.md) · [根变更日志](../../CHANGELOG.md)

本轮新跑的静态检查覆盖迁移 lint、Flyway 校验、Spotless、测试约定、Java 可读性、按真实变更文件检查注入和多行结构字符串、配置治理、环境变量、结构治理资产、文档结构和 Shell 语法。以上检查通过，代码量快照单独失败。本地报告核对到最新改法的领取 Mapper 6 例和宽 DAG 3 例通过。生产容量、生产锁等待、冷归档回读、Join 全路径、正式 PR CI 和 Sonar 尚无本候选的完成证据。

本轮另执行 `./mvnw -o -ntp -pl batch-worker/dispatch,batch-orchestrator -am -Dtest=FileDispatchReceiptPollClaimIntegrationTest,DispatchReceiptPollIntegrationTest,EndToEndSummarySqlIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`。真实 PostgreSQL 等隔离依赖内 18 例通过，0 失败、0 错误、0 跳过，Maven reactor 构建成功。该执行复核了最新分支代码的已覆盖行为，第 2 项双事务竞争缺口仍存在。

## 第五轮收尾回应（2026-12-08）

- **容量报表对账**：新增 `distinct_requests` 列；同一请求因多个实例/运行产生重复行时，对账返回 `MISMATCH: duplicate request rows`，不再用同一 JOIN 结果自证。新增「一个根请求两个实例」反例。
- **领取事务边界**：仓储不再暴露可脱离事务的合并领取方法，改为 `selectReceiptPollCandidateIds` + `claimReceiptPollByIds` 两步，由调度器在同一 `TransactionTemplate` 内执行；真实事务用例覆盖两事务竞争（`SKIP LOCKED`）与回写回滚后可再领。
- **Java 参数规范**：`markReceiptPollAcked`、`deferReceiptPoll` 改为接收参数对象，状态常量下沉到 Mapper SQL；仓储方法不再超参数阈值。
- **交付材料**：根 `CHANGELOG.md` 补充本次生产行为、迁移与配置条目；代码量快照按最终暂存范围由正常钩子重新生成。
- **验证**：dispatch 全模块 308 例、容量统计 11 例通过；迁移、格式、测试约定与文档门禁通过。
- **仍未覆盖**：PR CI、Sonar、生产计划采样与目标环境验收。
