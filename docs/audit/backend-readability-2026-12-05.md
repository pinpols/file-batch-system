# 后端 Java 可读性深查 · 2026-12-05

## 审查完整性报告

**判定（`61b034a1f`）：生产 Java 的两项控制流规则已全扫；全后端逐文件语义审查未完成。** 已有源码证据的发现共 10 项，前轮 4 项已整改并定向回归，扩围新增 6 项仍开放。10 是已知发现数，不能用来估计全仓问题总数或审查完成率。

| 生产 Java 模块 | 两项规则实扫文件 | 宽泛捕获候选（处） | 冗余 else 候选（处） | 有记录的定向复核范围 |
|---|---:|---:|---:|---|
| Common | 368 | 0 | 1 | 无模块级语义结论 |
| Console API | 1,268 | 54 | 2 | 渠道就绪、批量审批 |
| Orchestrator | 801 | 17 | 0 | 实例回报与工作流收尾；另查归档 Mapper XML |
| Trigger | 135 | 0 | 0 | misfire 审批后状态推进 |
| Worker | 461 | 1 | 2 | Pipeline 异常边界、Import 文件日期回退 |
| Java SDK | 96 | 0 | 2 | Kafka 批内分区推进及恢复语义 |
| security-scan | 9 | 0 | 0 | 无模块级语义结论 |
| **合计** | **3,138 / 3,138** | **72** | **7** | **79 处命中分布在 41 个文件** |

**分母核对。** `git ls-files` 口径下，4,869 个 Java 文件 = 上表 3,138 个 + `src/test` 下 1,693 个 + 其他 38 个（测试支撑 25、示例 11、部署和脚本各 1）。测试有 E2E 场景抽查和定向测试记录，未逐文件语义验收。非 Java SDK 仅 Go 消费协议有定向发现；Python、Rust、TypeScript SDK 仅盘点。SQL/XML 中定向看过渠道与归档 Mapper；独立 SQL、自动化脚本等没有全量语义审读记录。配对前端不在本报告范围内。

**如何解读结果。** 上表用机器清单相同的模块前缀与 `src/main/java` 范围，对每个文件直接调用仓库控制流规则，覆盖存量行。79 处是规则命中，未逐项裁定，且与人工发现有交集，不应与 10 项相加。反过来，Trigger 两项规则均无命中，人工核对仍找出了错指 DAG 的注释。55 项通过的测试仅用于前轮四项整改，不能证明其余文件可读。

**全仓结案条件。** 尚缺三类证据：逐项裁定 79 处候选（问题、合理保留及理由）；为剩余生产、测试、SDK、SQL 和脚本文件记录语义审读或有理由的排除；对 6 项开放发现按下文验收条件记录修复或保留决定。当前可签收的是规则扫描覆盖及前轮整改。

## 首轮审查

基线：`fix/workbook-calendar-preflight`，HEAD `4becbc05c` 加审查时工作区。工作区有在途编辑，以类和方法为定位依据。参照[编码约定](../coding-conventions.md)与[可读性路线图](../plans/java-readability-refactoring-roadmap-2026-08-12.md)。以下为当前实现的静态证据，优先级按误读后果排序。

| 优先级与位置 | 当前证据与误读后果 | 建议与验收 |
|---|---|---|
| 高：Worker `AbstractPipelineStepExecutionAdapter`，类注释 44–53、`doExecute` 183–203 | 注释承诺异常都会标记失败并转响应。文件读取、创建实例、发布执行属性均在 `try` 之前；发布属性时甚至已经拿到了实例。入口 `execute` 只有 `finally`。仅凭类契约无法判断调用方何时会收到异常、何时已有实例可供收尾。 | 写清三个阶段：创建前、已创建但未进入阶段执行、进入阶段执行。以读取抛错、阶段抛错分别核对异常传播、响应及失败标记；不要为配合旧注释直接扩大 catch。 |
| 高：Console `ConsoleTenantReadinessService`，类注释 34–38、`checkChannels` 135–155 | 注释称启用渠道配置为空或非 NONE 鉴权缺端点会阻断。实际只在需要鉴权且配置为空时产生检查项；Mapper `FileChannelConfigMapper.xml:194–203` 查出了 `target_endpoint`，这里没有读取。`ConsoleTenantReadinessServiceTest` 还明确要求 NONE + `{}` 可以就绪。读者会高估 `ready` 对端点完整性的保证。 | 对齐注释、测试名和规则。验收应能从测试区分 NONE + 空配置、PASSWORD + 空配置、PASSWORD + 非空配置但无端点。最后一种是否应阻断属于业务决定。 |
| 中：Orchestrator `TaskOutcomeInstanceProgressor.advance` 75–89、`refreshActiveNodes` 147–154 | 同一个 `activeNodes` 被传入 `TaskOutcomeDagProgressor`，在 69、133 行移除/加入节点，随后调用方清空集合并按最新 node_run 回填。入口从同一个 `node` 再读它来判断 Workflow 是否继续，表面看不出这已经不是派发前的游标。 | 让完成节点的步骤显式给出刷新后的活跃节点，用该结果判断收尾。验收分开核对兄弟节点仍活跃和 END 后无活跃节点；保留现有 report 事务和读写顺序。 |
| 中：Java SDK `KafkaTaskConsumer.processPolledRecords` 226–236、`handleRecordAndMaybeCommit` 343–388 | 调用方用 `!handleRecordAndMaybeCommit(rec)` 决定跳过本批同分区后续记录。WITHHOLD、RETRY_LATER、提交异常都返回 false，但前者按分区时间重试，后两者走 `seekAndPause`；方法名没有说明返回值控制的是批内遍历。 | 用能表达“本批此分区能否继续”的返回名或结果类型，保留分支各自的暂停/恢复策略。验收覆盖三种延后原因及同一批其他分区仍能提交。 |

## 覆盖与检查

`python3 scripts/ci/report-java-readability-inventory.py` 统计生产 Java 3,138 个：Common 368、Console 1,268、Orchestrator 801、Trigger 135、Worker 461、SDK 96、security-scan 9。人工追踪上表四条路径；其余模块仅机器盘点，非 Java SDK、前端不在本轮。32 个至少 700 行的文件仅作为候选，不据此判定需要拆类。

- `python3 scripts/ci/check-java-readability.py`：通过，检查显式类型及配置代理约定，不覆盖上表的语义。
- `python3 scripts/ci/report-java-readability-inventory.py --check docs/stats/java-readability-inventory.md`：失败，审查时工作区生成结果与快照不同，差异包括大类行数及公开方法行号；待在途源码稳定后重新生成核对。
- 未执行 Maven 测试、集成测试或真实服务验证；表中的验收条件是后续行为保持要求，本轮未改变实现。

## 整改与定向回归

在 `fix/consolidate-backend-validation` 工作区完成四项整改。Worker 明示异常收尾边界，并增加读取抛错和阶段抛错用例；Console 保留既有就绪规则，补充有鉴权配置但无端点的用例。普通回报和硬超时两条路径都使用节点推进后返回的活跃节点快照；SDK 用具名结果区分继续处理与暂缓本批同分区后续记录。

- Maven 定向 `test`：Console 就绪检查 13 项、Worker 生命周期 11 项、Orchestrator 回报及 DAG 收尾 16 项、SDK 位移决策及背压 15 项；共 55 项通过，无失败或跳过。
- `./mvnw -q test-compile`、Java 可读性静态检查与刷新后的机器清单一致性检查均通过。未执行完整测试套件或真实服务联验。

## 扩围复核 · `61b034a1f`

此前四项已关闭，不能据此关闭全仓可读性审查。对 3,138 个生产 Java 文件逐文件运行 `check-java-control-flow.py` 中的 `code_mask`、`redundant_else_lines`、`generic_catch_lines`，得到 7 处提前终止后的 else、72 处业务层宽泛捕获候选。常规控制流和空判断门禁只查新增行；本次干净工作树上的门禁通过不代表存量为零。显式类型与配置代理门禁和机器清单一致性检查通过。

| 可定位证据 | 维护判断及关闭条件 |
|---|---|
| Trigger `TriggerScheduledRecoveryService.java:477–489` | 注释称根据成功节点协调 DAG，代码却在发布 outbox 后把计划发生记录由 MISFIRE_PENDING 改为 REQUESTED。优先改正注释，使读者能定位审批、请求、发生记录三者的关系。 |
| Go `sdk/go/client/consumer.go:92–101` | Withhold 的跨语言说明指向 Java RETRY_LATER。Java 消费器把 WITHHOLD 的分区定时重试和 RETRY_LATER 的背压恢复分开；应按分区提交约束解释对应关系，避免暗示恢复策略相同。 |
| Import `ImportIngressScanner.java:1248–1305` | 文件名未匹配、正则非法、日期解析失败都返回 null 并尝试默认业务日。调用点无法区分来自配置还是文件的失败；应明确回退条件，保留当前缺省值与日志行为。 |
| Console `DefaultConsoleApprovalApplicationService.java:256–298` | 批量批准与拒绝各自复制逐项执行、异常清洗和结果收集。此处宽捕获保护同批剩余项，不能机械收窄；两种操作应共用相同失败呈现策略并保留逐项结果。 |
| Orchestrator `SuccessInstanceArchiveMapper.xml:119–153` | 坏引用统计与归档候选复制相同终态清单和时间条件。维护时需保证基础候选一致，但后者独有的排除、排序和加锁必须仍可见。 |
| E2E `WorkflowOccurrenceCatchUpApprovalE2eIT.java:239–575,1415–1682,4037–4305` | 同一类既描述审批响应丢失、日结竞争与外部事件，也管理子进程同步。优先按场景分组和隔离基础设施；拆分时保留原测试收集、竞争顺序与断言。 |

覆盖边界：仓库包含 4,869 个 Java 文件，其中 1,693 个位于 `src/test`。SQL/XML、非 Java SDK、脚本及测试按已跟踪源码盘点；仅上表及前一轮列出的链路有针对性的语义核对，不把其他文件记为逐行审查通过。全仓问题总量未知。此次为静态评估，未重跑 Maven。

## 2026-12-05 扩围整改

| 发现 | 实施结果 |
|---|---|
| Trigger 补跑注释 | 描述实际的 outbox 发布与发生记录状态转换，保留事务和调用顺序。 |
| Go 消费契约 | 指出分区位移约束对应 Java WITHHOLD，并说明两端恢复手段。 |
| Import 文件日期 | 单独匹配非法正则和日期解析失败，明确哪些情况进入默认业务日。继续保留两处日志和原默认值。 |
| Console 批量审批 | 收敛逐项决策、错误清洗和回显。保留顺序、固定成功状态和单项失败后继续的异常边界。 |
| 实例归档 | 两个 SQL 入口使用同一 MyBatis 终态与截止时间片段。坏引用聚合和归档的关联排除、排序及行锁仍在各入口。 |
| Workflow 补跑 E2E | 归组日志和子 JVM 启停复用。已有测试类、测试方法名、场景调用顺序、独立进程参数和业务断言继续可由现行 CI 选择器调用。 |

### 存量控制流候选裁定

7 处冗余 `else` 已消除。位置为 `ContentMaskingUtils:96`、`ConsolePushSender:204`、`WorkflowDagValidator:173`、`SqlStatementSplitter:147,151`、`MySqlStatementSplitter:107`、`FakeBatchPlatform:288`。位置及下表行号均以 `61b034a1f` 为准。

| 宽捕获位置 | 数量 | 裁定 |
|---|---:|---|
| `DefaultConsoleApprovalApplicationService:266,289` | 2 | 合并为一个逐项异常边界，保留清洗和继续处理。 |
| `DefaultConsoleKafkaLagQueryService:93` | 1 | 保留单组查询异常的部分结果，外层中断仍专门处理。 |
| `DefaultConsoleAiApplicationService:360,711,747`、`ConsoleAiController:172` | 4 | 保留调用失败时的费用结算、模型降级、原因链及流失败反馈。 |
| `AuditAspect:131,155,204,222,265,304,398,416` | 8 | 保留 AOP 原异常重抛、独立留痕、防止派生审计错误影响业务及无上下文回退。 |
| `DefaultConsoleFileDownloadApplicationService:118` | 1 | 保留存储驱动异常的不存在分类与系统失败翻译。 |
| `AlertEscalationNotifier:211,253,356` | 3 | 保留轮询停机区分、成功水位线之外的失败重试和单条投递失败状态。 |
| `AliyunSmsProvider:112,140,204`、`DingTalkNotificationSender:76,90,100,127`、`SmsNotificationSender:108`、`TencentSmsProvider:111,139,221`、`TwilioSmsProvider:139`、`WeComNotificationSender:72,96,151`、`WebhookDispatcher:279,367`、`ConsolePushSender:97,118,159,193,219` | 22 | 保留渠道配置、签名、载荷、客户端初始化和发送的现有失败分类及脱敏。推送超时、中断和未知结果继续分开。 |
| `DefaultConsoleReportExcelApplicationService:183,212,243,266` | 4 | 保留 POI 生成及反射投影的错误翻译。 |
| `ConsoleAuthenticationFilter:183`、`ConsoleLoginKeyPairService:138,162,177`、`AliyunCaptchaVerifier:92`、`CaptchaCrypto:43,56`、`CloudflareTurnstileVerifier:75`、`TencentCaptchaVerifier:108` | 9 | 保留公开认证入口失效 Cookie 兼容、密钥异常翻译和验证码供应商失败路径。 |
| `DataQualityCheckExecutor:184`、`DryRunEndpointProbe:90` | 2 | 保留坏配置的既定 DQ fallback 及探测失败的 dry-run 告警。 |
| `DefaultCompensationService:234`、`DefaultRetryGovernanceService:248,298`、`BatchDayReplayService:636` | 4 | 保留事务失败留痕、候选重试失败状态和输出重放逐项隔离。 |
| `HttpPollSensorPolicy:127`、`SensorSqlValidator:67`、`SensorStateMachine:159` | 3 | 保留 HTTP 等待与失败区分、SQL 解析错误翻译和传感器策略的执行边界。 |
| `DefaultTaskOutcomeService:111`、`ResultVersionWriter:248` | 2 | 保留装配失败诊断与历史快照策略的兼容回退。 |
| `CrossDayDependencyResolver:97,244`、`WorkflowGraphValidator:373,535,632`、`WorkflowWaitSensorSpecValidator:50` | 6 | 保留 JSON 配置错误、跨日解析失败状态和图校验提示。 |
| `TaskDispatchExecutor:170` | 1 | 保留单条 Worker 任务失败的隔离和结果归集。 |
| **合计** | **72** | **2 处合为 1 处，另 70 处保留原边界。** |

以上覆盖命名发现和扫描候选。剩余文件的逐行语义审读仍按原审查覆盖边界认定。

已复核 31 个既有 JUnit 方法选择器及源码排序。展开 MyBatis 片段后，两条归档 SQL 与基线逐词一致。定向 Java 测试中，单测及 SDK testkit 共 140 项通过，真实 PostgreSQL 归档回归 2 项通过。Go SDK 的 `go test ./client/...` 通过。

- Java SDK `SqlAtomicHandlerTest` 68 项通过。Workflow 补跑定向回归首轮 6 项中 5 项通过，独立结算 JVM 启动超时 1 项。单独重跑同一方法的两种结算模式后，2 项均通过。
