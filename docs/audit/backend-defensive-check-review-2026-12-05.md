# 后端过度防御与重复判定复核（2026-12-05）

## 实施结果（取代下方初审建议）

基线 `83e84f8ef` 的 84 处嵌套已全部处理；7 处白名单相关位置包含在 84 处中。28 处双判候选实际折叠 26 处；`QuotaReservationSupport` 的 `owner`、`BatchDayCatchUpReconciliation` 的 `data` 保护的是下一次解引用，保留。

- 生产配置守卫报告缺少哪项配置；Spark 参数执行路径不同：`null` 白名单不能作为空集合放行非空输入，改为返回 `CONFIG_INVALID`。已用直接设置 null 的属性对象验证；未验证 YAML 绑定会产生 null。
- `dependencyRules` 两次读取之间可能被旧配置回退逻辑重新赋值，第二次判定保留。已合并实时事件数据判空、启动参数字符串转换；`PageRequest` 构造器保证页大小为正，游标分页删除重复非空判断。
- 延迟指标两条入口均保留租户检查，仓储删除 6 个重复 guard；6 个无分组聚合以 `long` 表达 SQL 非空契约。Redis 的 Lua 整数不能证明 Spring 客户端在所有执行模式下都返回非空值，本次保留客户端兜底。
- 删除两个全仓无调用的构造器。`StoreStep` 仍有测试直接构造缺少依赖的实例；保留相应分支。另两个有测试调用的便利构造器及可选依赖、认证与租户边界均保留。Redis namespace 使用共享的 `batch.kafka.namespace` 属性，报错文案正确。
- `check-empty-checks.py` 已覆盖新增行内的同类嵌套。全工程 `mvn test-compile` 通过；最终复跑 8 个定向 Java 测试类共 102 例通过（含 `ConsoleQuerySupportTest` 的 21 例），门禁 5 个单测通过。文档结构、脚本治理检查通过。未做全量集成测试。

以下为实施前静态扫描快照，保留原始行号供追溯；其中“84 处均为纯噪声”“7 处均为启动期失败”“3 组均可复用”及“Redis 兜底必不可达”的判断由上述复核结果更正。

## 范围与结论

- 仓库 `file-batch-system`，分支 `fix/workbook-calendar-preflight`，HEAD `83e84f8ef`，工作区干净。
- 范围：`batch-common`、`batch-trigger`、`batch-orchestrator`、`batch-console-api`、`batch-worker` 的 `src/main/java`，另核对 `sdk/java` 中同类写法 1 处。
- 方法：全仓正则扫描产生候选，再逐处打开源码核对参数来源、构造路径和调用方。脚本只产生候选，下列结论均经过人工判定。
- 结论：未发现新增的阶段性缺陷。真正的语义风险只有一类（`requireNonNull` 把可空的「空」变成 NPE），其余是纯噪声、跨层重复判定和测试专用构造器留下的生产分支。**本文只记录发现和建议，未修改任何代码，未编译、未运行测试。**

### 结论摘要

| 类别 | 处数 | 性质 |
|---|---|---|
| A · `requireNonNull` 包在可空参数外，把「视为空」变成 NPE | 1 类，7 处有实际触发面 | 条件性语义降级，建议修 |
| B · `Objects.requireNonNull` 包进 `EmptyValues.isEmpty/isBlank` | 84（核心 5 模块 83 + SDK 1） | 参数可证明非空，纯噪声 |
| C · 同一表达式重复判空（`x == null \|\| isEmpty(x)` 等） | 17 + 11 | 重复判定，可折成单次 |
| D · 同一方法内对同一值重复计算/重复判断 | 3 组 | 重复，可复用局部变量 |
| E · 跨层重复的租户 guard 与恒不成立的 `count == null` | 6 + 2 / 8 | 重复与死分支 |
| F · 测试专用构造器顺带留下的生产 null 分支 | 4 个类，含 2 个零引用构造器 | 结构冗余 |
| G · 保留（合理防御） | 若干 | 非缺陷 |

---

## A. 条件性语义降级：`requireNonNull` 把「空」变成 NPE

`EmptyValues.isEmpty/isBlank/hasText` 的形参是 `@Nullable` 且契约是 `null -> true/false`
（`batch-common/src/main/java/io/github/pinpols/batch/common/utils/EmptyValues.java:30-68`）。
因此 `EmptyValues.isEmpty(Objects.requireNonNull(x))` 与原写法**不等价**：`x` 为 null 时，
原写法返回 `true`（视为空），包上 `requireNonNull` 后变成抛 `NullPointerException`。

当参数来自 Spring 绑定的集合属性、或来自外部输入时，这条路径可被触发：

| 文件:行 | 参数来源 | 触发条件与后果 |
|---|---|---|
| `batch-worker/atomic/.../runtime/AtomicExecutorProductionGuard.java:133` | `sql.getAllowedDataSourceBeans()`，`SqlExecutorProperties` 的 `List` 字段 | YAML 写成 `allowed-data-source-beans:`（空值）时绑定为 null；本方法在 `@EventListener(ApplicationReadyEvent.class)` 执行，NPE 会顶掉「白名单为空」的 fail-closed 告警/异常，排障信息全丢 |
| 同上 `:148` | `sp.getAllowedSchemas()` | 同上，`allowed-schemas:` 空值 |
| 同上 `:164` | `http.getAllowedHostPatterns()` | 同上，`allowed-host-patterns:` 空值 |
| 同上 `:179` | `shell.getCommandWhitelist()` | 同上，`command-whitelist:` 空值 |
| 同上 `:191` | `spark.getAppResourceAllowlist()` | 同上，`app-resource-allowlist:` 空值 |
| `batch-worker/atomic/.../spark/SparkSubmitTaskExecutor.java:306,335` | `props.getAllowedConfKeyPrefixes()`、`props.getAppArgRegexAllowlist()` | 同上；这两处由 #1265 与其它配置项一起套上 `requireNonNull` |

这 7 处的 `requireNonNull` 没有正向收益（`EmptyValues.isEmpty` 已经处理 null），
却新增了一条启动期失败路径。改为 `EmptyValues.isEmpty(props.getXxx())` 即恢复「空 = 空」语义，
守卫会正常输出原有告警文案。**这是本次唯一建议按缺陷处理的一类。**

> 边界：仓库内没有任何代码把上述集合字段显式设为 null（`setAllowedSchemas(null)` 等检索为 0），
> 因此该风险依赖「YAML 空值把集合属性绑成 null」这一 Spring 绑定行为，**本次未用真实配置文件复现**。
> 即使该行为不成立，这 7 处仍是纯噪声（见 B 类）。

---

## B. 纯噪声：`Objects.requireNonNull` 包进 `EmptyValues.isEmpty/isBlank`

共 **84 处**（核心 5 模块 83 处 + `sdk/java` 1 处），涉及 51 个文件。
这些位置的实参都可证明非空（构造器归一化、刚构造的局部集合、Mapper 返回的 List），
所以包装既不改变判定结果、也不可能触发断言，只让读者误以为这里存在 null 风险。
与 A 类的区别正是参数是否可空：可空时 `requireNonNull` 会改变语义（见 A 节），非空时它只是噪声。
仓库自己的规约也禁止这种写法：

- `EmptyValues` 类注释：不新增对象判空包装方法（`EmptyValues.java:23`）。
- `Preconditions` 类注释：禁止用 `Objects.requireNonNull` 替代项目统一的异常体系（`Preconditions.java:21-22`）。

按模块分布：orchestrator 35 / worker 26 / console-api 16 / common 6 / sdk 1。
Top 文件：

| 文件 | 处数 | 行号 |
|---|---|---|
| `batch-orchestrator/.../service/DispatchChannelSnapshotService.java` | 6 | 53, 104, 212, 219, 220, 231 |
| `batch-worker/atomic/.../runtime/AtomicExecutorProductionGuard.java` | 5 | 133, 148, 164, 179, 191（同 A 类） |
| `batch-common/.../redis/BatchRedisNamespace.java` | 4 | 17, 21, 37, 41 |
| `batch-orchestrator/.../replay/WorkflowRunReplayPreviewService.java` | 4 | 205, 667, 717, 726 |
| `batch-console-api/.../config/TenantJobDefinitionApplySupport.java` | 4 | 152, 265, 422, 473 |
| `batch-orchestrator/.../archive/SuccessInstanceArchiveService.java` | 3 | 75, 149, 254 |
| `batch-orchestrator/.../workflow/DefaultWorkflowNodeDispatchService.java` | 3 | 630, 800, 1018 |
| `batch-worker/import/.../quality/DatasetRuleEvaluator.java` | 3 | 157, 203, 243 |
| `batch-common/.../kafka/BatchKafkaTopicNamespace.java` | 2 | 17, 36 |

其余各处见附录清单。**统一改法：删掉 `Objects.requireNonNull(...)` 外壳即可，不动其他逻辑。**

### 参数可证明非空的三类情况（删掉外壳即可）

1. **构造器已归一化的字段**（6 处）：`BatchKafkaTopicNamespace.java:16`
   `this.namespace = namespace == null ? "" : namespace.trim()`；`BatchRedisNamespace.java:16`
   同样三目归一后再赋给 `prefix`。字段在构造器内不可能为 null。
2. **同文件内刚构造出的局部集合**（例如 `DispatchChannelSnapshotService.java:53/104/231` 的
   `channelCodes(...)`、`BundlePlanParams.dispatchChannelCodes(...)` 均返回新建 `LinkedHashSet`，
   实现见 `DispatchChannelSnapshotService.java:343-347`、`BundlePlanParams.java:89-95`）。
3. **Mapper / 流式结果的 List**（例如 `SuccessInstanceArchiveService.java:75`、
   `ProcessStagingBusinessCleanupTransaction.java:60`、`ProcessStagingOrphanCleaner.java:200`、
   `JobPushDeliveryService.java:102`、`TerminalNotificationArchiveService.java:59`、
   `JobPushIntakeService.java:49`）：MyBatis 查询列表不会返回 null。

### 归因

这批写法不是有意设计的防御。`git log -S` 定位到 `#1265`（`6e3e9668e`）首次批量引入（88 处），
`#1280`（`4ef3993b5`）收敛到 86 处，`#1474`（`acc3f46a4`）做工具类改名（`EmptyChecks` → `EmptyValues`）时
原样保留了 84 处：该提交前后 `src/main` 的命中数都是 84，属机械改名，未逐处核对参数可空性。

---

## C. 重复判定：同一表达式的 null 判断与空判断并存

`EmptyValues` 已把 null 视为空，再写 `x == null || isEmpty(x)` / `x != null && !isBlank(x)`
就是两次判定。**折叠时必须确认外层 null 判断是否在为后续解引用做保护**，
例如 `QuotaReservationSupport.java:17` 的 `request.owner() == null` 必须保留（后面要读 `owner().tenantId()`），
`BatchDayCatchUpReconciliation.java:94` 的 `response.data() == null` 同理。

### C1 同时带 `requireNonNull` 的双重判定（17 处，三层冗余）

| 文件:行 | 表达式 |
|---|---|
| `batch-orchestrator/.../config/OrchestratorDataSourceConfiguration.java:71` | `hikariConfig.getDriverClassName()` |
| `batch-orchestrator/.../service/BatchDayAlertDetails.java:34` | `triggerRequest.getParentNodeCode()` |
| `batch-orchestrator/.../workflow/DefaultWorkflowNodeDispatchService.java:630` | `plan.getPartitions()` |
| `batch-orchestrator/.../workflow/DefaultWorkflowNodeDispatchService.java:800` | `workflowNode.getWorkerGroup()` |
| `batch-orchestrator/.../workflow/DefaultWorkflowNodeDispatchService.java:1018` | `partition.getWorkerCode()` |
| `batch-orchestrator/.../replay/WorkflowRunReplaySourceResolver.java:69` | `startNode.getSourcePayloadProtected()` |
| `batch-orchestrator/.../scheduler/CrossDayDependencyReconciler.java:123` | `workflowNode.getCrossDayDependencies()` |
| `batch-orchestrator/.../domain/workflow/CrossDayDependencySpec.java:53` | `consumeVersionStrategy` |
| `batch-console-api/.../config/TenantJobDefinitionApplySupport.java:265` | `spec.getWatermarkField()` |
| `batch-console-api/.../realtime/ConsoleRealtimeRedisPubSubConsumer.java:165` | `envelope.dataJson()` |
| `batch-console-api/.../realtime/ConsoleRealtimeRedisPubSubConsumer.java:188` | `envelope.dataJson()`（同文件第二处） |
| `batch-console-api/.../notification/.../ConsoleWebhookDomainEventListener.java:42` | `event.tenantId()` |
| `batch-console-api/.../domain/job/.../DefaultConsoleJobRecoveryService.java:245` | `request.getCompensationType()` |
| `batch-worker/dispatch/.../stage/AckDispatchStep.java:72` | `receiptCode` |
| `batch-worker/dispatch/.../infrastructure/DispatchStepExecutionAdapter.java:87` | `context.getRawPayload()` |
| `batch-worker/export/.../infrastructure/ExportStepExecutionAdapter.java:93` | `context.getRawPayload()` |
| `batch-worker/import/.../runtime/BatchManifest.java:90` | `requiredFiles` |

其中 `BatchDayAlertDetails:33-34`、`DefaultWorkflowNodeDispatchService:799-800` 与 `:1017-1018`、
`DispatchStepExecutionAdapter:86-87`、`ExportStepExecutionAdapter:92-93`、`AckDispatchStep:71-72`、
`ConsoleRealtimeRedisPubSubConsumer:165`、`ConsoleWebhookDomainEventListener:41-42` 的外层 null 判断
**是必需的**（后面要解引用或取值），只需去掉空判断里的 `requireNonNull` 并合并两段。
`DefaultWorkflowNodeDispatchService:629-630` 已有 `plan.getPartitions() == null`，
`:630` 的 `requireNonNull` 完全多余。

### C2 未用 `requireNonNull` 的双重判定（11 处）

| 文件:行 | 说明 |
|---|---|
| `batch-common/.../config/ProductionRuntimeConfigurationGuard.java:91` | `value == null \|\| isBlank(value)` |
| `batch-orchestrator/.../workflow/DefaultWorkflowDagService.java:264` | `nodeCode == null \|\| isBlank(nodeCode)` |
| `batch-orchestrator/.../workflow/DefaultWorkflowDagService.java:345` | `fromNodeCode == null \|\| isBlank(fromNodeCode)` |
| `batch-orchestrator/.../governance/UnknownExternalOutcomeCloser.java:42` | `getCurrentInvocationId() == null \|\| isBlank(...)` |
| `batch-orchestrator/.../quota/QuotaReservationSupport.java:17` | `owner() == null` **保留**，其余可折叠 |
| `batch-console-api/.../realtime/ConsoleRealtimeReplayStore.java:73` | `afterCursor == null \|\| isBlank(afterCursor)` |
| `batch-console-api/.../domain/job/.../BatchDayCatchUpReconciliation.java:94` | `data() == null` **保留**（后续解引用） |
| `batch-worker/import/.../plugin/GenericJdbcMappedImportLoadPlugin.java:391` | `allowed != null && !isEmpty(allowed)` → `!isEmpty(allowed)` |
| `batch-worker/import/.../infrastructure/ImportErrorOutputStorage.java:47-48` | `badRecords == null \|\| isEmpty(badRecords)` |
| `batch-worker/import/.../quality/TrailerControlRecord.java:75` | `raw == null \|\| !hasText(raw)` |
| `batch-worker/import/.../quality/TrailerControlRecord.java:89` | 同上，第二个字段 |

另有一处特殊：`batch-console-api/.../shared/query/ConsoleQuerySupport.java:51`
`rows.size() >= pageSize() && !isEmpty(Objects.requireNonNull(rows))`——`rows.size()` 已经解引用，
若 `rows` 为 null 会先在 `size()` 抛出，后面的 null 包装是死代码；该段整体是「满页才给游标」的判断，
第一段已保证非空，第二段仅在 `pageSize() <= 0` 时有意义。

---

## D. 同一方法内重复计算或重复判断

| 文件:行 | 问题 |
|---|---|
| `batch-console-api/.../config/DefaultConsoleTenantConfigCopyService.java:519` 与 `:532` | 同一方法对同一个 `dependencyRules`（`:517` 的 `.toList()` 结果）做了两次 `isEmpty(requireNonNull(...))`，第二次可复用第一次的结果 |
| `batch-console-api/.../realtime/ConsoleRealtimeRedisPubSubConsumer.java:165` 与 `:188` | 同一 `envelope.dataJson()` 的空白判断写了两遍 |
| `batch-orchestrator/.../service/LaunchParamResolver.java:167-169` | `String.valueOf(v)` 算两次（`checkedText` 与 `returnedText` 同值），后者可复用前者 |

---

## E. 跨层重复的租户 guard 与恒不成立的 `count == null`

### E1 文件治理指标租户 guard 三层重复

- `FileGovernanceRepository.java:243, 251, 260, 267, 276, 286`：6 个指标方法各自
  `if (!EmptyValues.hasText(tenantId)) return 0L / List.of();`
- `FileGovernanceMetricsCacheService.java:45`（`load`）、`:89`（`write`）再各判一次。
- 生产入口 `FileGovernanceScheduler.collectLatencyMetrics:104-113` 的 tenantId 来自
  `properties.getReconcile().getDefaultTenantId()`，默认 `CommonConstants.DEFAULT_TENANT_ID`（非空白）；
  另一入口 `loadLatencyMetrics:176` 经 Controller `@RequestParam String tenantId`
  （`FileGovernanceController.java:98-101`）确实可能传空白，由 `load:45` 拦下。

结论：repository 侧 6 处 guard 在生产链路上到不了，且 `compute():59` 本身没有 guard，
三层里「两处有、一处无」属历史叠加。**对外行为（空租户返回空指标）应保持不变**，
收敛时应把 guard 统一到 `load`/`write`（或统一放到 `compute`），再删 repository 侧。

### E2 `count == null ? 0L : count` 死分支（8 处）

| 文件:行 | 依据 |
|---|---|
| `FileGovernanceRepository.java:133, 148, 247, 272` | SQL 为 `select count(1)`，恒返回行数（`FileGovernanceMapper.xml:464, 494`） |
| `FileGovernanceRepository.java:255, 281` | SQL 已写 `coalesce(max(...), 0)::bigint`（`FileGovernanceMapper.xml:472-477, 505-512`） |
| `batch-console-api/.../rbac/RedisLoginFailureStore.java:53, 59` | Lua 脚本执行 `ZCARD`，恒返回整数（该类 `:31, :38` 附近的脚本定义） |

属无害兜底，但会让读者以为查询可能返回 null。可简化为直接返回，或保留并加一行说明「兜底」。
**不建议**顺手改动 DTO 组装处的空判断——那里是真实可空语义。

---

## F. 测试专用构造器顺带留下的生产 null 分支

| 文件 | 构造器 | 生产分支 | 核实结果 |
|---|---|---|---|
| `batch-console-api/.../rbac/ConsoleTenantReadinessService.java` | 6 参构造器 `:64-81` | `:198` `workerRegistryMapper == null`、`:217/:223` `tenantDatabaseContext != null`、`:234` `resourceSchedulerProperties == null` | **6 参构造器全仓零调用者**（含测试；测试用 9 参 `@InjectMocks`），属死构造器 |
| `batch-worker/export/.../stage/StoreStep.java` | 3 参构造器 `:70-75` | `:166` `fileRecords == null \|\| storageProperties == null`、`:261` `formatStrategyRegistry == null` | **3 参构造器全仓零调用者**；2 参构造器仅测试使用 |
| `batch-worker/core/.../infrastructure/DefaultStepExecutionAdapter.java` | 1 参构造器 `:63` | `:125` `taskExecutionClient == null` | 仅测试使用 |
| `batch-console-api/.../ops/ConsoleOpsQueryService.java` | 4 参构造器 `:117-130` | `:148`、`:410`、`:430`、`:454` | 仅测试使用；生产装配走 7 参 `@Autowired` 构造器 |

`ConsoleTenantReadinessService` 6 参构造器来自 `#1531`（`63de3a982`，「支持无专属 Worker 时回退平台共享池」），
不是遗留漂移；但配套的 `@Autowired` 9 参构造器已存在，6 参版本已无调用方。

建议：两个零引用构造器（`ConsoleTenantReadinessService` 6 参、`StoreStep` 3 参）直接删除，
对应的 null 分支随之消失；其余按 [R12](java-readability-reassessment-2026-11-11.md) 已记录的
「测试专用 null 构造器」路径处理——测试改传 mock/空实现后再删分支。

---

## G. 保留：有依据的防御，不建议改

| 位置 | 保留理由 |
|---|---|
| `ProcessMetrics.java:76, 95, 114, 132, 158` 的 `registry == null` | `MeterRegistry` 来自 `ObjectProvider.getIfAvailable()`（`:60-63`），类注释明确「无 registry 全部降级 no-op」，`noop()` 工厂（`:71-74`）专供测试。与 `PipelineStageMetrics:36` 同一约定，属有意设计 |
| `ConsoleAiTools` 的 `diagnosticService` 判空 | 经 `DefaultConsoleAiApplicationService.resolveTools:1149` 的 `ObjectProvider.getIfAvailable()` 注入 |
| `OrchestratorConfigCacheService` 的 cache 槽判空 | Javadoc 明确 calendar/window 故意传 null，用于区分「未配置」与「配置为空」 |
| `ConsoleTenantGuard`、`InternalAuthFilter` 的判空 | 鉴权与租户越权拦截边界，属跨信任边界校验 |
| `BatchDayCatchUpOperationStore` 的入口租户前置 | 外部请求入口的契约校验 |
| `WorkflowRunReplaySnapshotResolver.readMap:403-416` | 返回非 null 或抛 `invalidSnapshot()`，其后的判空只是为了表达意图 |

---

## H. 门禁缺口

`scripts/ci/check-empty-checks.py` 只拦截 diff 新增的
`.isEmpty()/.isBlank()/.size()==0/CollectionUtils.*`，不覆盖 `Objects.requireNonNull`
嵌在 `EmptyValues` 判空里的写法。这正是 `#1265`/`#1474` 能批量引入 84 处同类代码、
且后续门禁未报警的原因之一。若要防止再引入，需要在该脚本增加一条针对
`(EmptyValues|SdkEmptyValues)\.\w+\(\s*Objects\.requireNonNull\(` 的 diff 级规则。

---

## 建议执行顺序

1. **A 类 7 处**：去掉 `requireNonNull`，恢复「空 = 空」语义。风险最低，收益明确（守卫文案不被 NPE 顶掉）。
2. **B 类按模块分批**：orchestrator → console-api → worker → common → sdk，逐文件删除外壳。
   语义等价，只需「编译 + 该模块测试」，不必新增测试。
3. **C 类**：与 B 类同批处理，但**逐处确认外层 null 判断是否在保护后续解引用**（见 C 节保留清单）。
4. **D/E 类**：D 属类内小改；E1 先确认「空租户返回空指标」仍是契约，再把 guard 收敛到一处。
5. **F 类**：删除两个零引用构造器，其余按 R12 既有路径处理。
6. **H 类**：若需要防回归，补门禁规则并同步 `scripts/ci/README.md`。

---

## 未验证项与限制

- 本次**未编译、未运行测试、未跑 Sonar/PMD**，也未做运行时验证；结论全部来自静态扫描与源码阅读。
- 行号基于 `fix/workbook-calendar-preflight` @ `83e84f8ef` 工作区，后续改动会使其漂移。
- A 类的触发面依赖 Spring 对空 YAML 值绑定集合属性的行为，**未用真实配置文件复现**。
- 未覆盖：`src/test`、SDK 其余语言、MyBatis XML 与迁移脚本、运行时动态行为；
  `Preconditions.require`/Spring `Assert` 的用法未纳入本次统计。

## 附录：84 处 `EmptyValues/SdkEmptyValues.*(Objects.requireNonNull(...))` 清单

| 模块 | 文件与行号 |
|---|---|
| batch-common | `kafka/BatchKafkaTopicNamespace.java:17,36`；`redis/BatchRedisNamespace.java:17,21,37,41` |
| batch-orchestrator | `application/archive/SuccessInstanceArchiveService.java:75,149,254`；`application/plan/BundlePlanParams.java:142`；`application/service/governance/RetryRequeueCoordinator.java:171,189`；`application/service/replay/BatchDayReplayRangeOperationService.java:169`；`application/service/replay/WorkflowRunReplayPreviewService.java:205,667,717,726`；`application/service/replay/WorkflowRunReplaySnapshotResolver.java:338`；`application/service/replay/WorkflowRunReplaySourceResolver.java:69`；`application/service/task/TaskOutcomeInstanceProgressor.java:311`；`application/service/task/TaskOutcomeWorkflowFinalizer.java:56`；`application/service/workflow/CrossDayDependencyResolver.java:192,350`；`application/service/workflow/DefaultWorkflowNodeDispatchService.java:630,800,1018`；`application/service/workflow/WorkflowConditionEvaluator.java:327`；`application/service/workflow/WorkflowRunExecutionSnapshot.java:245,259`；`config/OrchestratorDataSourceConfiguration.java:71`；`domain/workflow/CrossDayDependencySpec.java:53`；`infrastructure/file/BundleArrivalLauncher.java:504`；`infrastructure/scheduler/CrossDayDependencyReconciler.java:123`；`service/BatchDayAlertDetails.java:34`；`service/DispatchChannelSnapshotService.java:53,104,212,219,220,231`；`service/LaunchParamResolver.java:168` |
| batch-console-api | `domain/job/infrastructure/DefaultConsoleJobRecoveryService.java:245`；`domain/notification/infrastructure/ConsoleWebhookDomainEventListener.java:42`；`domain/notification/service/ConsoleWebhookService.java:141`；`domain/notification/service/JobPushDeliveryService.java:102`；`domain/notification/service/JobPushIntakeService.java:49`；`domain/notification/service/TerminalNotificationArchiveService.java:59`；`infrastructure/config/DefaultConsoleTenantConfigCopyService.java:519,532`；`infrastructure/config/TenantJobDefinitionApplySupport.java:152,265,422,473`；`infrastructure/realtime/ConsoleRealtimeRedisPubSubConsumer.java:165,188`；`shared/query/ConsoleQuerySupport.java:51`；`support/web/ConsoleApiExceptionHandler.java:147` |
| batch-worker | `atomic/.../runtime/AtomicExecutorProductionGuard.java:133,148,164,179,191`；`atomic/.../spark/SparkSubmitTaskExecutor.java:306,335`；`core/.../support/AbstractPipelineStepExecutionAdapter.java:185`；`dispatch/.../infrastructure/DispatchStepExecutionAdapter.java:87`；`dispatch/.../infrastructure/channel/FrozenDispatchChannelResolver.java:42`；`dispatch/.../infrastructure/channel/HttpDispatchChannelAdapter.java:160,167`；`dispatch/.../infrastructure/channel/RemoteFilesystemDispatchSupport.java:581`；`dispatch/.../infrastructure/channel/SftpDispatchChannelAdapter.java:465`；`dispatch/.../stage/AckDispatchStep.java:72`；`export/.../infrastructure/ExportStepExecutionAdapter.java:93`；`export/.../region/ExportRegionResolver.java:48`；`import/.../infrastructure/ImportDataQualityService.java:131`；`import/.../infrastructure/quality/DatasetRuleEvaluator.java:157,203,243`；`import/.../jdbc/JdbcMappedImportSpec.java:469`；`import/.../runtime/BatchManifest.java:90,95`；`process/.../cleanup/ProcessStagingBusinessCleanupTransaction.java:60`；`process/.../cleanup/ProcessStagingOrphanCleaner.java:200` |
| sdk/java | `core/.../dispatcher/KafkaTaskConsumer.java:276` |
