# 五语言 SDK 对齐矩阵(亲核版)

> **本次 Workflow 改造的适用范围**：下表已于 **2026-11-29** 按当前源码完成五语言逐文件复核与行号刷新。经源码核查，当前五语言 SDK 仍未声明/消费 `replayCapabilities` 和 `replayExecutionGuard`（`git grep` 0 命中）；平台 DTO 支持不等于 SDK 支持。普通 claim/report 与冻结依赖快照、分区参数、Replay 副作用能力应分别核对，不得以基础 conformance 推导“本次改造五语言全部对齐”。
>
> Replay 能力缺失保持 UNKNOWN/失败关闭。Java 的非幂等 HTTP 执行开始确认（`PlatformHttpClient.java:119-121` + `TaskDispatcher.java:229-264`）与通用 Replay 能力合同分开维护；后续开放通用 SDK Replay 仍需落实声明上报、执行前匹配和结果未知恢复。下述执行计时改造不替代该验收。

> **用途**:回答"五语言 SDK 哪些对齐 / 哪些没对齐"。每格都附 `文件:行号` 证据,可复核。
> **配套**:[`byo-sdk-guide.md`](byo-sdk-guide.md)(设计与定位)、[`byo-conformance-contract.md`](byo-conformance-contract.md)(契约用例)。
> **核查日期**:2026-11-29(基于当前源码逐文件亲核，覆盖 2026-06-17 初核与 2026-10-25/11-10 增量证据)。改动 SDK 协议/能力后请同步本表。

## 执行入口计时增量核对（2026-10-25）

| 语言 | 当前接入点 | 取消与失败边界 |
|---|---|---|
| Java | `TaskDispatcher` 在业务处理器前调用 `PlatformHttpClient.confirmExecutionStarted` | 确认失败不执行、不伪造失败回报；明确取消走取消结果 |
| Go | `Worker.dispatch` 在业务协程内使用带 `details.executionStarted` 的 `RenewRequest` | 租约撤销或响应失败不执行、不回报；取消走既有取消结果 |
| Python | `_confirm_execution_entry` 复用单次续租；`renew` 单独拒绝 409 | 不将 409 视为 CLAIM 幂等成功；确认失败不执行、不回报 |
| TypeScript | `WorkerLifecycle` 在处理器前续租确认，优先使用 CLAIM 当前 invocation | 确认异常保留控制面失败口径；明确取消不进入处理器 |
| Rust | `serde`/`http`/`kafka` 构建提供 `execute_after_start_confirmation` | 自定义执行桥必须包裹业务调用；错误不回报为业务失败，取消结果单独处理 |

计时信号不设置非幂等副作用证据，不改变处理器参数或业务批处理逻辑。Rust 自定义 `MessageHandler` 没有统一自动派发器，因此公开保护入口通过真实 HTTP 用例验证，宿主仍需按 [Rust README](../../sdk/rust/README.md) 接入；不能把可调用能力等同于所有外部宿主已升级。其余旧矩阵保留历史证据边界。

2026-11-10 隔离集成验证补充：Java SDK 经真实 Kafka 和控制面 HTTP 进入业务处理器前，已可从 PostgreSQL 回读非空执行尝试身份、执行开始时间和与处理器一致的 invocation；幂等业务未写非幂等开始标记，最终任务、Workflow 和业务记录均成功。验证范围和命令见[系统设计验证记录](../plans/system-design-capacity-validation-plan-2026-11-09.md)；其他四种语言、混版和异常恢复不能由此结果推断。

同日 Go 样例经独立租户、真实 Kafka、API key 鉴权和控制面完成任务，并在修正停机请求体后主动下线；执行身份及 Worker 状态已回读。该样例为 echo 任务，不等同于故障恢复或其他语言的运行证据。

同日 Rust 样例实际运行时发现执行桥漏接入口确认，任务成功但平台未记录执行身份和开始时间；样例接入 SDK 确认入口后，拒绝确认的反例及真实控制面正常路径已验证。样例原 SIGTERM 钩子为空，现已接入 SIGTERM 和 SIGINT；隔离环境中向运行中的样例发送 SIGTERM 后，所测任务完成并回报，Worker 主动下线。同步处理器仍须先返回，具体验证边界见[系统设计验证记录](../plans/system-design-capacity-validation-plan-2026-11-09.md)。

同日 Python 样例将 SIGTERM 和 SIGINT 接入停止流程；隔离环境中运行任务时发送 SIGTERM，所测任务完成回报并主动下线。TypeScript 样例同场景发现一次停机触发两次下线，SDK 现复用并发停止过程；修复后所测任务成功且仅下线一次。上述均为单次样例链路，不代表故障恢复或目标环境验收。

## 0. 怎么读这张表 + 核查方法论(重要)

本表是**逐文件亲核**的结果,不是 grep 汇总。原因:基于单点 `grep` 的快速扫描在这件事上容易系统性误判,根因是——

- **能力实现按语言惯例分散**:薄档(Go/Rust/TS)的**幂等**和 retry 打包在 `resilience.*` 里,**不在** `handler.*`。只 grep `handler.*` 会得出"无幂等"的错误结论。
- **富档模板路径有层级**:Python 类型化模板在 `handler/typed/_typed_*.py`,不在 `handler/_import.py`。查错路径会得出"没接 ADR-037"。

**复核守则**:判定某能力"缺失"前,必须 `grep -rn '<符号>' sdk/<lang>/`(全目录,不限单文件),并打开实现文件确认,不能凭单点 grep 下结论。判定"已落 main"要按 `main` 分支实际内容核对,不看 PR 状态。

## 1. 两档定位(有意,不是缺口)

| 档 | 语言 | 定位 | 含 |
|---|---|---|---|
| 富档 first-party | **Java / Python** | batteries-included | 协议引擎 + ADR-037 + 幂等 + **atomic 执行器**(shell/sql/http/storedproc)+ **typed 模板**(import/export/process/dispatch)+ **builtin handlers** |
| 薄档 BYO | **Go / Rust / TS** | 只稳协议,逻辑租户自带 | 协议引擎 + ADR-037 + 幂等 + 单一 `TaskHandler` 接口;**无** typed 模板 / atomic / builtin(有意) |

## 2. 协议引擎 + 生命周期(五语言**必须**对齐)

| 维度 | Java | Python | Go | Rust | TS |
|---|---|---|---|---|---|
| register 字段齐 | ✅ `wire/RegisterRequest.java:33-62`（15 字段齐） | ✅ `client/client.py:253-294`（15 字段齐） | ✅ `client/lifecycle.go:159-173`（核心 9 字段；省可选指纹） | ✅ `client/lifecycle.rs:160-174` + `reqwest_transport.rs:378-402` | ✅ `client/lifecycle.ts:264-279`（核心 8 字段；省可选指纹） |
| Kafka `workerType`（含 `taskType` 回退） | ✅ `dispatcher/TaskDispatchMessage.java:41` (`@JsonAlias("taskType")`) | ✅ `dispatcher/dispatcher.py:355, 507` (`workerType` 回退 `taskType`) | ✅ `client/consumer.go:26, 39-61` | ✅ `kafka.rs:248` (`alias = "taskType"`) | ✅ `client/consumer.ts:31, 155-157` |
| protocolVersion 注册门禁 | ✅ `"v2"` `wire/RegisterRequest.java:61` | ✅ `"v2"` `client/client.py:271` | ✅ `"v2"` `client/lifecycle.go:172` | ✅ `"v2"` `client/reqwest_transport.rs:372-402` | ✅ `"v2"` `client/lifecycle.ts:278` |
| renew 409 → 弃任务/停 handler | ✅ `scheduler/LeaseRenewalScheduler.java:108-124`（2026-11-29 补齐 409 与 404/410 同分支） | ✅ `scheduler/_lease.py:105-118`（2026-11-29 补齐 409 与 404/410 同分支） | ✅ `client/transport.go:601-607` → `scheduler.go:339-346` | ✅ `client/scheduler.rs:186-191` (`drop_local: true`) | ✅ `client/transport.ts:124-130` → `scheduler.ts:192-198` |
| renew `cancelRequested` → 取消 | ✅ `scheduler/LeaseRenewalScheduler.java:105-107` | ✅ `scheduler/_lease.py:123-125` | ✅ `client/scheduler.go:348-351` (`MarkCancelled`) | ✅ `client/scheduler.rs:175-182` | ✅ `client/scheduler.ts:180-186` |
| deactivate 优雅告别 | ✅ `client/BatchPlatformClient.java:281-293`（`OFFLINE`+时间） | ✅ `internal/_lifecycle.py:190-231`（`OFFLINE`+时间） | ✅ `client/lifecycle.go:600-606` → `transport.go:565-572`（仅 `tenantId/workerCode`） | ✅ `client/lifecycle.rs:204-206` → `reqwest_transport.rs:409-413`（`"{}"`） | ✅ `client/lifecycle.ts:579-589` → `transport.ts:461-470`（`OFFLINE`+时间） |
| backpressure pause/resume | ✅ `dispatcher/KafkaTaskConsumer.java:254-299` | ✅ `internal/_kafka.py:452-502` | ✅ `client/consumer.go:170-179` + `lifecycle.go:220-227` | ✅ `client/consumer.rs:114-117` + `decide.rs` + `kafka.rs` | ✅ `client/consumer.ts:202-213` + `lifecycle.ts:246-258` |
| 401/403 fail-fast | ✅ `dispatcher/TaskDispatcherRetryCoordinator.java:69-76, 155-162` | ✅ `retry/_retry.py:137-138` → `dispatcher.py:466-471, 586-589` | ✅ `protocol/decide.go:94-95` + `transport.go:505-507` | ✅ `decide.rs:106-107` + `transport.rs:105, 117` | ✅ `decide.ts:79` + `transport.ts:91, 402` + `lifecycle.ts:497-500` |

> **2026-11-29 逐文件核查修复项**：
> - **周期续租 409 缺失（已修复）**：此前 Java `LeaseRenewalScheduler.java` 与 Python `scheduler/_lease.py` 仅对 `404 / 410` 触发 `lease-revoked` 取消，漏掉了 `409 Conflict`（尽管 Python `_http.py:205` 已抛 `status_code=409`）。现已在 Java 与 Python 中补齐 `409` 取消分支并新增单测回归，与 Go/Rust/TS 真正对齐。
> - **Python `workerType` 回退**：`dispatcher.py:507` 已带 `taskType` 回退；本轮同步补齐 `:355` `pausedTaskTypes` 检查的 `taskType` 回退。

## 3. ADR-037(断点续跑/可靠提交)+ 幂等(五语言齐)

| 能力 | Java | Python | Go | Rust | TS |
|---|---|---|---|---|---|
| P1 SdkCheckpoint + State + InMemory | ✅ `checkpoint/` | ✅ `task/checkpoint.py:22, 42, 59` | ✅ `client/checkpoint.go` | ✅ `client/checkpoint.rs` | ✅ `client/checkpoint.ts:31, 56` |
| P2 commit 三合一(save+限流上报+取消) | ✅ `task/SdkCommitCoordinator.java:87-100` | ✅ `task/context.py:138-189` | ✅ `client/handler.go:160-188` | ✅ `client/handler.rs:276`(+`try_commit:300`) | ✅ `client/checkpoint.ts:179-199` |
| P3 SdkTaskStopped → CANCELLED | ✅ `task/SdkTaskStoppedException.java:14` + `SdkAbstractTaskHandler.java:41-53` | ✅ `exceptions.py:113-128` + `typed/_resumable.py` | ✅ `client/checkpoint.go:111-135` + `lifecycle.go:379-384, 473-494` | ✅ `client/checkpoint.rs:244` + `handler.rs:458` | ✅ `client/checkpoint.ts:93-103` + `lifecycle.ts:452-462` |
| typed 模板接 P1-P3(import/export/process) | ✅ `handler/typed/` | ✅ `handler/typed/_typed_*.py` + `_resumable.py` | 〇 无 typed(薄档) | 〇 无 typed(薄档) | 〇 无 typed(薄档) |
| typed dispatch 接 ADR-037 | ❌ 不接(P4 deferred) | ❌ 不接(P4 deferred) | — | — | — |
| **幂等** wrapper + Store + Noop/InMemory + 测试 | ✅ 声明式 `idempotent/`(`@Idempotent`；内置 `NoOp`，无生产 `InMemory` 实现) | ✅ 声明式 `idempotent/`(`@idempotent` + `NoOp`/`InMemory`) | ✅ `client/resilience.go:126` `WithIdempotency` + `Noop`/`InMemory` | ✅ `client/resilience.rs:137` `with_idempotency` + `Noop`/`InMemory` | ✅ `client/idempotency.ts:49` `withIdempotency` + `Noop`/`InMemory` |

> **幂等风格分两类(都对)**:富档声明式(注解/装饰器,搭注册层);薄档显式包装函数(语言惯例)。语义一致:原子 `tryAcquire/find/record/release` + in-flight 短路 + 失败释放占位。
> **dispatch 不接 ADR-037 是对齐的有意为之**:Java 和 Python 的 dispatch 模板都不接(ADR-037 P4 并行流明确 deferred),非缺口。

## 4. 富档 batteries:Java ↔ Python 对称(一一对应)

| 类别 | Java | Python |
|---|---|---|
| atomic 执行器 | Http/Shell/Sql/StoredProc AtomicHandler | `_http/_shell/_sql/_stored_proc.py` |
| builtin handlers | DelimitedCodec/FileImport/HttpDispatch/QueryExport | `_delimited/_file_import/_http_dispatch/_query_export.py` |
| typed 模板 | Import/Export/Process/Dispatch | `_typed_import/export/process/dispatch.py` |
| 幂等件 | `Idempotent` / `IdempotencyKeyResolver` / `SdkIdempotencySnapshot` / `SdkIdempotencyStore` / `SdkIdempotentHandler` | `_handler` / `_key_resolver` / `_entity` / `_store.py` |

> 差异(2026-11-14):Java `SqlAtomicHandler` 按连接的数据库产品切换语句切分规则,MySQL / MariaDB 用 MySQL 规则,其余用 PostgreSQL 规则;Python `_sql.py` 的连接为 asyncpg 形态,只支持 PostgreSQL 规则。两端对 PostgreSQL 的切分结果一致。

## 4.5 Kafka offset-commit 契约

每条派单消息的处置决定一个 disposition,consumer 据此决定是否提交 offset。**权威源**:[`wire-protocol.md`](wire-protocol.md) §A、契约 fixture [`16/17/18-kafka-schema-version-*`](../api/sdk-contract-fixtures) + [`28-kafka-paused-task-type-drop`](../api/sdk-contract-fixtures)。命名:Java `DispatchDecision` / Go `MessageDisposition` / Python `DispatchDisposition` / Rust `MessageOutcome` / TS `PipelineOutcome`。

**契约固化的 4 行 —— 五语言已一致**(2026-06-17 亲核 + Rust/TS 有断言测试):

| 场景 | 提交 offset? | 理由 / 权威 |
|---|---|---|
| 成功受理 / 重复投递(ACCEPTED) | ✅ 提交 | 已受理,offset 前移 |
| 缺失 / 空白 schemaVersion | ✅ 提交(按 v1) | fixture 16:缺省按 v1 **accept** |
| **未知大版本(v3+)** | **❌ 不提交** | **fixture 18 硬契约 `do NOT commit`** / `sdkMustNot: commit offset for a rejected message`；不得跨越未确认记录 |
| 跨租户 | ❌ 不提交 | 安全 fail-closed：不 claim、不执行，且不得跨越未确认记录 |
| draining / 平台 PAUSED\|DRAINING / 容量背压 | ❌ 不提交 | 保留当前消息，按平台状态或 Worker 容量暂停消费，条件恢复后重试 |
| fatal(认证 / 不可恢复协议错误) | ❌ 不提交 | worker fail-fast 停止,由部署修复后重启;broker 从旧 committed offset 重投 |

> 五语言均不得提交越过 schema-reject / foreign-tenant 消息，当前实现均只暂扣受影响分区并等待约 2 秒重试；容量暂停仍按各自容量控制执行。五语言新消费组默认从最早保留位置读取，Python、Rust、TypeScript 在业务处理前固定当前读取位置；这不是确认当前消息。TypeScript 显式选择最新位置时，首次位置保存失败后转交仍可能漏读。分区转交与异常验证按语言和测试层级分别记录，见[统一复核记录](../review/system-design-capacity-code-review-2026-11-10.md)。消息可能重投，不能以 offset 代替业务幂等。

**decode / parse-error —— 已固化为 commit-skip(fixture 30,五语言对齐)**

损坏 / 非 JSON / 无法反序列化的 poison 记录:**跳过并提交 offset(commit-skip)**,让分区前移过这条损坏数据——否则一条 corrupt 消息会永久 head-of-line 阻塞分区(重读→重败→永不前移)。§A 只约束 schemaVersion 不覆盖 decode,故此前 Java/Python(提交跳过)与 Go/TS(withhold)分歧;已加 [`30-kafka-decode-error-commit-skip`](../api/sdk-contract-fixtures) fixture 固化 + schema 加 `kafka:"commit-skip"` 枚举值,并把 Go/TS 对齐:

| SDK | decode/parse-error | 验证 |
|---|---|---|
| Java | DROP_TERMINAL → 提交（`KafkaTaskConsumer.java:410-424`） | `KafkaTaskConsumerCommitDecisionTest.shouldCommitOffset_whenMessageTerminallyInvalid` (`:141`) |
| Python | DROP_TERMINAL → 提交（`_kafka.py:392-425`） | contract runner `_assert_kafka_decode_commit_skip` (`tests/contract/test_contract_runner.py:726`) |
| Go | `DispositionDecodeError` → 提交（`consumer.go:147-150`, `lifecycle.go:240-244`） | `TestWorker_DecodeErrorCommitSkips` (`client/lifecycle_test.go:541`) |
| TS | `parse-error` → `committed:true`（`consumer.ts:66-67, 159-166`） | `tests/consumer.test.ts:184`, `tests/consumer-disposition.test.ts:19` |
| Rust | `RecordDisposition::DecodeError` → `OffsetAction::Advance`（`kafka.rs:336, 693, 705`） | conformance compute + `tests/contract.rs` |

> `drop-message`(fixture 28 paused / schema-reject / foreign-tenant)= 跳过**不提交**(可重投);`commit-skip`(fixture 30 decode)= 跳过**并提交**(不可恢复的 poison)。两者是 schema `kafka` 枚举里语义相反的两个值。

**历史教训(2026-06-17)**:Java 曾对未知大版本返回 `DROP_TERMINAL`(提交,**违反 fixture 18** 静默丢 v3 任务);Python 早期无差别 commit 整批;decode 行 Go/TS 与 Java/Python 分歧。已在 PR #545/#546(disposition+schema)/ #550(诚实记录)/ 本 PR(decode 固化)闭环。**核查此类问题必须逐 SDK 实际读 consumer 的 disposition 分支 + 比对 fixture,不能只看 happy-path 或假设"一致"**——decode 分歧正是逐语言通读 Rust/TS 实现才暴露的,需对全部五语言逐一核对后再下"五语言一致"结论。

## 5. 非阻断差异与发布边界（2026-11-29 逐文件核查）

| 项 | 现状 | 性质 |
|---|---|---|
| `pausedTaskTypes` 运行时接线 | Python `dispatcher.py:354-363` 已接线；Java `HeartbeatDirective` 解析但 `TaskDispatcher.applyPlatformDirective` 未过滤（平台当前固定下发空集合）；Go/Rust/TS 仅在决策核实现并通过 fixture 28，未接入运行时 `OnMessage` | 中等边界差异；若平台后续启用按 `workerType` 暂停需同步四语言运行时 |
| `deactivate` 请求体字段 | Java/Python/TS 发送 `{tenantId, workerCode, status:"OFFLINE", heartbeatAt}`；Go 仅发 `{tenantId, workerCode}`；Rust 发 `"{}"`（后端 `WorkerController` 走 Header 兜底且不 `@Valid`，五语言均可正常下线） | 低风险形态差异 |
| `RegisterRequest` 可选指纹字段 | Java/Python 发送完整 15 字段；Go 省略 `status/heartbeatAt/hostName/hostIp/processId/currentLoad`；TS 省略主机/进程/构建指纹（后端均允许为空） | 低风险形态差异 |
| Java `InMemory` 幂等存储 | Python/Go/Rust/TS 生产代码均内置 `Noop` + `InMemory`；Java core 仅内置 `NoOp`（`InMemory` 仅在单测 `RecordingStore`） | 低风险便利性差异 |
| 发布渠道 | PyPI / crates.io / npm 尚未 publish(待 1.0) | 发布动作,非代码对齐 |
| 结构化日志 + traceId | Java 有 SLF4J+MDC;Go/Rust/TS 走租户 BYO 日志 | 薄档**有意**边界;可补的是示例文档而非 SDK 代码 |
| OTel/metrics exporter | Java 暴露 getter;其它语言租户自接 | 同上,BYO |

## 6. 结论（2026-11-29 复核收口）

2026-11-29 逐文件复核覆盖基础协议引擎、ADR-037 断点续跑、幂等、富档对称性与 Kafka offset 决策，并现场修复了 Java/Python 周期续租漏判 HTTP 409 的真实对齐缺陷（五语言单测与契约测试均已实跑通过）。薄档/富档定位、§5 所列非阻断形态差异与发布动作继续按边界维护。**当前新增 Replay 合同仍不在该对齐范围内，五语言通用 SDK 不能据此被认定已支持安全重放**；是否开放该能力及需要的实现/验证见本文开头和当前总方案。

> 历史offset-commit核查记录：五行决策曾完成五语言对齐(见 §4.5):4 行 schema/paused/tenant 由 fixture 16/17/18/28 + PR #545/#546 闭环;decode/parse-error 行由 fixture 30 钉成 commit-skip,Go/TS 已对齐。
