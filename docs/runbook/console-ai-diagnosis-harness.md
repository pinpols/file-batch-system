# Console AI 诊断 Harness 运维与回退手册

> 适用范围：`batch-console-api`（local / staging / prod）
> 前置条件：具备目标环境的配置变更与 `batch-console-api` 滚动发布权限、Prometheus 指标查询权限及应用日志查看权限；紧急阻断入口需具备网关/Ingress 变更权限。
> 最后核查：2026-12-13（对齐 `ConsoleAiProperties`、`ConsoleAiDiagnosisConfiguration`、`ControlledDiagnosisOutboundGate`、`SpringAiDiagnosisRankingAdapter` 与 `ConsoleAiDiagnosisMetrics`）

本文是 Console AI 诊断 Harness 的权威值班运维、可观测与紧急回退手册。入口按副作用拆分：纯只读事实卡为 `GET /api/console/ops/job-instances/{instanceId}/diagnosis-harness`；可能触发模型外发与预算预占的候选排序固定为 CSRF 双提交保护且必填 `Idempotency-Key` 的 `POST /api/console/ops/job-instances/{instanceId}/diagnosis-harness/ranking`（缺失幂等键返回 `400`，同键重试复用首次结果，避免重复计费）。

---

## 1. 边界与默认态

| 维度 | 当前实现与约束 |
|---|---|
| 默认运行态 | **纯确定性规则 + 内置本地知识库**（`batch.console.ai.diagnosis.ranking-enabled=false`）。启动期装配 `FailClosedDiagnosisOutboundGate` 与 `DisabledDiagnosisRankingAdapter`，**零外部模型客户端依赖、零外部模型调用**。 |
| 与 AI 总开关的关系 | 诊断事实卡链路**独立于** `batch.console.ai.enabled` 与聊天用户/角色白名单（`allowed-users` / `allowed-authorities`）。任意具备作业实例只读权限的已认证 Console 角色（`ROLE_ADMIN`、`ROLE_AUDITOR`、`ROLE_TENANT_ADMIN`、`ROLE_TENANT_USER`、`ROLE_OPERATOR`）均可查看当前租户下的结构化事实卡；`CLUSTER_DEEP` 深度集群事实严格仅对 `ROLE_ADMIN` 开放。 |
| 排序外发前提 | 仅当 `batch.console.ai.diagnosis.ranking-enabled=true` **且** 调用方通过 `POST /api/console/ops/job-instances/{instanceId}/diagnosis-harness/ranking` 显式请求排序 **且** 可选检查项数量大于 1 **且** 存在可用 `ChatClient` Bean（来自 `ConsoleAiClients.primary()` 或容器内 `ChatClient`）时，才会发起最多 1 次只读排序调用；未配置可用 `ChatClient` 时自动回退为 `DisabledDiagnosisRankingAdapter`。 |
| 业务主链隔离 | 诊断 Harness 严格限定在 `batch-console-api` 只读路径，**不接触** `batch-orchestrator`、`batch-trigger`、`batch-worker-*`、报表或出数主链，不写数据库，不启用工具调用、自动重试或跨模型提供方故障切换。 |
| 数据暴露与回退保障 | 外发仅发送最小脱敏投影 `RedactedDiagnosisProjection`（不含业务表原始记录、原始日志或凭据）。任何门控拒绝、超时、模型异常或排序校验失败均**自动安全回退为服务端模板事实卡**，不阻断值班排查。 |

---

## 2. 开关与配置生效方式

所有配置定义于 `batch-console-api/src/main/resources/application.yml` 与 `ConsoleAiProperties.Diagnosis`，并在启动期通过 `@PostConstruct validateGovernanceSettings()` 执行强校验；**越界配置会直接导致 `batch-console-api` 启动 fail-fast**（抛出 `IllegalStateException: AI diagnosis settings are outside supported bounds`）。

| Spring 属性 | 环境变量 | 默认值 | 合法区间 | 变更生效方式 | 安全回滚值 |
|---|---|---|---|---|---|
| `batch.console.ai.diagnosis.ranking-enabled` | `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED` | `false` | `true` / `false` | 需重启 / 滚动发布 `batch-console-api` | `false` |
| `batch.console.ai.diagnosis.max-concurrent-rankings` | `BATCH_CONSOLE_AI_DIAGNOSIS_MAX_CONCURRENT_RANKINGS` | `2` | `1..16`（整数） | 需重启 / 滚动发布 `batch-console-api` | `2` |
| `batch.console.ai.diagnosis.ranking-timeout` | `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_TIMEOUT` | `8s` | `1s..60s`（`Duration`） | 需重启 / 滚动发布 `batch-console-api` | `8s` |
| `batch.console.ai.diagnosis.circuit-breaker-failure-threshold` | `BATCH_CONSOLE_AI_DIAGNOSIS_CIRCUIT_BREAKER_FAILURE_THRESHOLD` | `3` | `1..20`（整数） | 需重启 / 滚动发布 `batch-console-api` | `3` |
| `batch.console.ai.diagnosis.circuit-breaker-open-duration` | `BATCH_CONSOLE_AI_DIAGNOSIS_CIRCUIT_BREAKER_OPEN_DURATION` | `60s` | `5s..600s`（`Duration`） | 需重启 / 滚动发布 `batch-console-api` | `60s` |

### 生效与灰度注意事项

1. **非热更新**：`ConsoleAiDiagnosisConfiguration` 在 Bean 装配期决定实例化 `FailClosedDiagnosisOutboundGate` + `DisabledDiagnosisRankingAdapter` 还是 `ControlledDiagnosisOutboundGate` + `SpringAiDiagnosisRankingAdapter`，且并发 `Semaphore` 与熔断阈值在构造期固定；修改环境变量或配置文件后必须执行 `batch-console-api` 滚动重启才会生效。
2. **开启排序前前置核查**：生产或预发布环境将 `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED` 改为 `true` 前，确认上游模型提供方配置、网络出口与密钥合规已就绪（凭据边界见 [credential-matrix.md](./credential-matrix.md)），并保持 `max-concurrent-rankings` 与 `ranking-timeout` 处于保守值（建议沿用默认 `2` 与 `8s`）。
3. **实例级隔离**：并发信号量与熔断器状态均保存在各 `batch-console-api` 实例内存中，多副本部署时总并发上限约为 `副本数 × max-concurrent-rankings`。

---

## 3. 紧急回退与在途请求处置

### 3.1 仅关闭模型排序（保留无模型事实卡）

当外部模型延迟抖动、配额耗尽、输出质量异常或需要立即停止模型外发，但仍需保留控制台作业诊断事实时，执行此回退：

1. 将目标环境配置调整为安全默认态：
   - 环境变量：`BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=false`
   - 或 Spring 属性：`batch.console.ai.diagnosis.ranking-enabled=false`
2. 对 `batch-console-api` 执行滚动重启 / 滚动发布（Docker Compose 或 Kubernetes Deployment rollout）。
3. 回退后核验：
   - 访问任意失败或卡住的作业实例诊断接口，确认服务端仍正常返回结构化事实卡与必看/可选检查项；
   - 查询 Prometheus，确认 `increase(batch_console_ai_diagnosis_requests_total{outcome="MODEL_RANKED"}[5m]) == 0`，且 `POST .../diagnosis-harness/ranking` 排序请求仅记录 `reason="MODEL_RANKING_DISABLED"` 降级计数，不再产生外部模型调用。

### 3.2 在途请求取消与延迟响应丢弃

回退发布期间或模型响应缓慢时，在途请求由前后端协同保障不会拖垮线程池或污染界面：

- **前端主动取消**：前端每次诊断请求持有独立 `AbortController`；用户切换作业实例、关闭诊断抽屉、重新发起查询或页面卸载时会立即中止在途 HTTP 请求，并丢弃迟到的旧响应。
- **后端硬超时与任务中断**：`SpringAiDiagnosisRankingAdapter` 将单次模型调用提交到专用守护线程池（`console-ai-diagnosis-ranking-*`），通过 `future.get(timeoutMillis, TimeUnit.MILLISECONDS)` 施加 `ranking-timeout` 硬上限；发生 `TimeoutException`、`InterruptedException`、`ExecutionException` 或其他运行时异常时立即调用 `future.cancel(true)` 并返回 `Optional.empty()`，由编排器降级为模板事实卡。
- **并发信号量幂等释放**：`DefaultConsoleAiDiagnosisOrchestrator` 通过 `try-with-resources` 管理 `DiagnosisOutboundGate.OutboundPermit`；`ControlledOutboundPermit.close()` 使用 `AtomicBoolean` CAS 保证并发 `Semaphore` 槽位仅释放一次，避免超时或异常路径导致槽位泄漏或重复释放。
- **调用后权限与时效复核**：即使模型调用在超时前返回，编排器仍会二次执行 `authorizationPort.authorize(request)` 并检查 `snapshot.isExpiredAt(completionTime)`；若主体权限已变更或快照已过期，立即丢弃模型结果并返回 `UNAVAILABLE` / `SNAPSHOT_EXPIRED`。

### 3.3 熔断器触发（`RANKING_CIRCUIT_OPEN`）的自动冷却与人工核查

- **触发机制**：模型排序连续失败（返回空、超时或抛运行时异常）达到 `circuit-breaker-failure-threshold`（默认 `3` 次）后，熔断器进入打开状态，持续 `circuit-breaker-open-duration`（默认 `60s`）。窗口内所有排序请求立即返回 `RANKING_CIRCUIT_OPEN` 并回退模板，**不占用并发槽位、不发外部请求**。
- **自动冷却恢复**：冷却窗口到期（`now >= openUntil`）后，下一笔排序请求自动放行试探；只要成功 1 次，`recordSuccess()` 即清零连续失败计数并关闭熔断窗口。若试探仍失败，熔断窗口顺延一个 `circuit-breaker-open-duration`。
- **人工核查步骤**：
  1. 在 Prometheus 查看 `batch_console_ai_diagnosis_ranking_degradations_total{reason=~"RANKING_CIRCUIT_OPEN|MODEL_RANKING_UNAVAILABLE"}` 是否持续上升，确认是偶发抖动还是持续故障。
  2. 检索 `batch-console-api` WARN 日志（关键字：`Diagnosis ranking model call timed out`、`Diagnosis ranking model call failed`、`Diagnosis ranking model returned invalid JSON`），区分上游超时、鉴权/配额失败还是模型输出格式漂移。
  3. 若冷却 2 个周期后仍反复重新触发熔断，不要盲目调大阈值或超时，应直接按 **3.1 节** 将 `ranking-enabled` 置为 `false` 止血，再排查模型提供方问题。

### 3.4 彻底停用诊断入口或疑似越权/异常外发处置

如出现疑似跨租户越权、角色分级异常（非 `ROLE_ADMIN` 看到 `CLUSTER_DEEP` 事实）、未授权外部模型调用或高敏合规事件，按以下顺序立即处置（同步遵循 [incident-response.md](./incident-response.md)）：

1. **切断模型外发**：立即设置 `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=false` 并滚动重启 `batch-console-api`。若怀疑全站 AI 外发链路存在凭据泄露或异常转发，同时关闭 `BATCH_CONSOLE_AI_ENABLED=false` 并轮换模型 API Key。
2. **阻断诊断入口（仅在怀疑入口鉴权/租户隔离缺陷时）**：在网关 / Ingress / WAF 层临时拦截 `GET /api/console/ops/job-instances/*/diagnosis-harness` 与 `POST /api/console/ops/job-instances/*/diagnosis-harness/ranking`（返回 `403` 或 `503`）。该阻断仅影响诊断卡片展示与排序，**不影响**作业列表、实例详情与后台批量调度执行。
3. **固定取证材料**：在回收旧 Pod / 容器前保留受影响时间窗内的：
   - `batch-console-api` 日志（含 `snapshotRef`、鉴权日志、排序降级 WARN 日志）；
   - 网关访问日志（请求路径、HTTP 状态码、操作主体与来源 IP）；
   - Prometheus 三项诊断指标快照。
   取证单据中严禁粘贴原始 Token、Cookie 或模型 API Key。
4. **恢复门禁**：未完成根因定位、修复及双租户只读隔离复测前，不得重新开启 `ranking-enabled=true` 或解除网关阻断。

---

## 4. Prometheus 可观测性指标与告警建议

指标定义于 `ConsoleAiDiagnosisMetrics`，遵循 Prometheus **低基数与非泄露约束**：
- 所有标签值均来自有限枚举白名单，未知或动态降级原因统一归一为 `OTHER`；
- **严禁**将 `tenantId`、`instanceId`、`snapshotRef`、用户名、异常堆栈或任意动态字符串写入标签；
- 当 `MeterRegistry` 不可用时安全跳过记录，不阻断诊断主链。

### 4.1 指标与标签清单

| Micrometer 指标名 | 类型 | PromQL 指标名 | 合法标签与枚举值 |
|---|---|---|---|
| `batch.console.ai.diagnosis.requests` | Counter | `batch_console_ai_diagnosis_requests_total` | `scenario`：`JOB_FAILED`、`JOB_STUCK`、`WORKFLOW_RUN`、`UNKNOWN`<br>`outcome`：`TEMPLATE_ONLY`、`MODEL_RANKED`、`DEGRADED`、`UNAVAILABLE` |
| `batch.console.ai.diagnosis.ranking.degradations` | Counter | `batch_console_ai_diagnosis_ranking_degradations_total` | `reason`：`MODEL_RANKING_DISABLED`、`RANKING_CONCURRENCY_LIMITED`、`RANKING_CIRCUIT_OPEN`、`MODEL_RANKING_UNAVAILABLE`、`RANKING_VALIDATION_FAILED`、`OTHER` |
| `batch.console.ai.diagnosis.duration` | Timer | `batch_console_ai_diagnosis_duration_seconds_bucket` / `_count` / `_sum` / `_max` | `scenario`：`JOB_FAILED`、`JOB_STUCK`、`WORKFLOW_RUN`、`UNKNOWN`<br>`ranking_requested`：`"true"`、`"false"` |
| `batch.console.ai.diagnosis.budget.settlement.failures` | Counter | `batch_console_ai_diagnosis_budget_settlement_failures_total` | 无动态标签（记录预算结算异常进入待补偿的次数，不阻断事实卡返回） |

### 4.2 常用 PromQL 查询

```promql
# 1. 各场景与结果分布（近 5 分钟请求速率）
sum by (scenario, outcome) (
  rate(batch_console_ai_diagnosis_requests_total[5m])
)

# 2. 按降级原因聚合的 5 分钟降级次数
sum by (reason) (
  increase(batch_console_ai_diagnosis_ranking_degradations_total[5m])
)

# 3. 诊断端到端 P95 耗时（区分是否请求模型排序；需启用直方图分桶）
histogram_quantile(
  0.95,
  sum by (le, scenario, ranking_requested) (
    rate(batch_console_ai_diagnosis_duration_seconds_bucket[5m])
  )
)

# 4. 诊断平均耗时（未启用 histogram bucket 时的替代视图）
sum by (scenario, ranking_requested) (
  rate(batch_console_ai_diagnosis_duration_seconds_sum[5m])
)
/
clamp_min(
  sum by (scenario, ranking_requested) (
    rate(batch_console_ai_diagnosis_duration_seconds_count[5m])
  ),
  1e-9
)
```

### 4.3 告警规则建议

> 以下阈值作为值班接入基线；实际接入监控平台时结合环境流量与 [slo-sli-catalog.md](./slo-sli-catalog.md) 的通知分级策略落地。

| 告警主题 | 建议 PromQL 表达式 | 持续时间 | 级别 | 关注点 |
|---|---|---|---|---|
| 排序熔断持续打开 | `sum(increase(batch_console_ai_diagnosis_ranking_degradations_total{reason="RANKING_CIRCUIT_OPEN"}[5m])) > 0` | `5m` | Warning | 外部模型连续故障导致熔断未恢复，建议评估关闭 `ranking-enabled` |
| 排序并发槽位持续饱和 | `sum(increase(batch_console_ai_diagnosis_ranking_degradations_total{reason="RANKING_CONCURRENCY_LIMITED"}[5m])) >= 10` | `5m` | Warning | 并发请求超限或模型响应偏慢拖占槽位，核查 `ranking-timeout` 与上游延迟 |
| 排序结果校验失败激增 | `sum(increase(batch_console_ai_diagnosis_ranking_degradations_total{reason="RANKING_VALIDATION_FAILED"}[10m])) >= 5` | `5m` | Warning | 模型输出漂移（伪造检查项、引用缺失或快照不匹配），需暂停排序外发并复核模型版本/提示词 |
| 纯事实卡诊断 P95 耗时异常 | `histogram_quantile(0.95, sum by (le) (rate(batch_console_ai_diagnosis_duration_seconds_bucket{ranking_requested="false"}[5m]))) > 2` | `5m` | Warning | 无模型链路本身变慢，重点排查 Console 只读库查询或集群诊断查询延迟 |
| 含排序诊断 P95 耗时接近超时上限 | `histogram_quantile(0.95, sum by (le) (rate(batch_console_ai_diagnosis_duration_seconds_bucket{ranking_requested="true"}[5m]))) > 7` | `5m` | Warning | 排序调用逼近默认 `8s` 硬超时，提前预警即将触发 `MODEL_RANKING_UNAVAILABLE` 与熔断 |

### 4.4 聊天预算校准指标

普通 AI 聊天按字符预算组装 `system prompt` 与 `promptPayload`（已含历史、页面上下文和知识片段），
`ConsoleAiMetrics` 只在 provider 返回正数 prompt usage 时记录两项 Summary；缺失或框架归零的 usage 不记录，
不得解释为零成本。两项指标均无标签，禁止加入租户、会话、对象或文本。

| Micrometer 指标名 | 类型 | PromQL 指标名 | 解读 |
|---|---|---|---|
| `batch.console.ai.budget.prompt.ratio` | DistributionSummary | `batch_console_ai_budget_prompt_ratio_count` / `_sum` / `_max` | `实际 promptTokens / 字符估算`；大于 1 表示估算偏低，小于 1 表示偏高 |
| `batch.console.ai.budget.prompt.deviation.abs` | DistributionSummary | `batch_console_ai_budget_prompt_deviation_abs_count` / `_sum` / `_max` | 实际与估算的绝对偏差；Micrometer Summary 忽略负数，方向看 ratio |

```promql
# 估算倍率的平均值（1 表示校准良好；持续 >1.5 应重新评估字符预算换算）
sum(rate(batch_console_ai_budget_prompt_ratio_sum[1h]))
/
clamp_min(sum(rate(batch_console_ai_budget_prompt_ratio_count[1h])), 1e-9)

# 绝对偏差的平均值（tokens）
sum(rate(batch_console_ai_budget_prompt_deviation_abs_sum[1h]))
/
clamp_min(sum(rate(batch_console_ai_budget_prompt_deviation_abs_count[1h])), 1e-9)
```

字符估算不覆盖工具定义（`ConsoleAiTools` schema）、工具调用触发的多轮回环累计 `promptTokens`、图片和 provider 内部分词差异，指标只用于校准单轮文本的 `max-turn-input-chars` 与知识片段预算，不能替代 `console_ai_monthly_usage` 或供应商账单。

> **口径提示（2026-12-16 实测）**：无工具调用的单轮文本对话与诊断排序中，`batch.console.ai.budget.prompt.ratio` 实测均值约 `0.99..1.02`（落在 `0.7..1.3` 内）；而触发 `ConsoleAiTools`（如 `getClusterDiagnostics`）的流式聊天因附带工具 schema 及多轮工具回环，实测 `ratio` 可放大至约 `2.5x`。评估字符预算系数时应区分「无工具单轮」与「带工具多轮」口径；月度成本封顶仍须以 `batch.console.ai.cost.provider-rates.*`（自定义 `openai-compatible.provider-name` 如 `deepseek` 自动复用 `openai-compatible` 费率）与 `monthly-budget-usd` 实测结算为准。

---

## 5. 值班排障速查表

| 降级原因码（`reason`） | 含义与触发源 | 影响面 | 值班处置动作 |
|---|---|---|---|
| `MODEL_RANKING_DISABLED` | `ranking-enabled=false`（默认 fail-closed），但调用方通过 `POST .../diagnosis-harness/ranking` 请求排序。来源：`FailClosedDiagnosisOutboundGate` / `ControlledDiagnosisOutboundGate`。 | **无故障影响**；服务端直接返回确定性模板事实卡，零模型调用，不计入熔断失败。 | 若环境本来就保持关闭态，属于预期行为，无需处理；若确认已在试点环境开启却仍出现该码，核查环境变量拼写及是否已完成 `batch-console-api` 滚动重启。 |
| `RANKING_CONCURRENCY_LIMITED` | 单实例并发排序槽位（`max-concurrent-rankings`，默认 `2`）已被占满，非阻塞抢占立即拒绝。来源：`ControlledDiagnosisOutboundGate`。 | 当次请求立即回退模板事实卡，不阻塞请求线程，不计入熔断失败。 | 先查 `ranking_requested="true"` 耗时是否因上游变慢而拉长；若上游正常且并发确实合理增长，可按需逐步调高 `BATCH_CONSOLE_AI_DIAGNOSIS_MAX_CONCURRENT_RANKINGS`（上限 `16`）并滚动发布。 |
| `RANKING_CIRCUIT_OPEN` | 连续失败达到 `circuit-breaker-failure-threshold`（默认 `3`），熔断器在 `circuit-breaker-open-duration`（默认 `60s`）窗口内快速拒绝。来源：`ControlledDiagnosisOutboundGate`。 | 冷却窗口内所有排序请求回退模板事实卡，零外部模型调用。 | 结合 `MODEL_RANKING_UNAVAILABLE` 与应用日志定位上游模型超时/报错原因；观察冷却窗口后是否自动恢复，若反复打开按 **3.1 节** 关闭 `ranking-enabled`。 |
| `MODEL_RANKING_UNAVAILABLE` | 已放行外发但模型未返回有效结果：包含 `ChatClient` 缺失、`ranking-timeout` 硬超时取消、网络/SDK 异常、返回空内容或非法 JSON。来源：`DefaultConsoleAiDiagnosisOrchestrator` / `SpringAiDiagnosisRankingAdapter`。 | 当次请求回退模板事实卡；**计入连续失败次数**，连续达到阈值将触发 `RANKING_CIRCUIT_OPEN`。 | 检索 `batch-console-api` WARN 日志确认是超时、上游 4xx/5xx 还是非法 JSON；核查模型提供方连通性、配额、密钥及 `batch.console.ai.enabled` 是否就绪。 |
| `RANKING_VALIDATION_FAILED` | 模型返回了结构化 JSON，但未通过 `DiagnosisRankingValidator` 先校验后展示门禁（归一化涵盖 `EMPTY_RANKING_RESULT`、`SNAPSHOT_REF_MISMATCH`、`DUPLICATE_CHECK_REF`、`UNKNOWN_CHECK_REF`、`UNKNOWN_SUPPORT_REF`、`MISSING_CHECK_PREREQUISITE`）。 | 模型输出被安全丢弃并回退模板事实卡，不会向前端展示伪造或缺失证据的检查项。 | 重点检查近期是否切换了模型版本、兼容端点或网关代理导致结构化输出质量下降；若持续出现，先关闭 `ranking-enabled=false` 并提交后端研发复核。 |
| `OTHER`（指标兜底枚举） | 非上述 5 类排序降级原因的统一归类（例如采集期发生尝试冲突 `ATTEMPT_CONFLICT_REFRESH_REQUIRED` 或其他未登记内部码）。来源：`ConsoleAiDiagnosisMetrics.normalizeDegradationReason`。 | 返回当前快照模板事实卡或提示刷新重试，不触发模型调用。 | 若为 `ATTEMPT_CONFLICT_REFRESH_REQUIRED` 说明作业实例正在并发重试推进，引导用户刷新页面即可；若出现不明峰值，检索对应时间窗应用日志确认具体内部码。 |

---

## 6. 试点前门禁核查（压测对照、供应商合规签审与样本盲评）

本节沉淀真实模型试点开启前的三类非纯编码门禁执行清单。在未完成目标环境实测与合规签审前，生产环境必须保持 `batch.console.ai.diagnosis.ranking-enabled=false`。

### 6.1 AI 故障隔离压测对照（AI-REL-03）

| 对照维度 | 对照组（AI 彻底关闭） | 实验组（AI 故障注入：超时 / 503 / 结算异常 / 并发饱和） | 放行门槛 |
|---|---|---|---|
| 核心调度与执行 | `batch.console.ai.enabled=false`、`ranking-enabled=false` | 上游模拟 10s 延迟（超过 8s 硬超时）与 50% 503 错误，持续 ≥ 15 分钟 | 作业/工作流按时完成率、分片派发延迟、Outbox 投递延迟与对照组差异 ≤ 5%，零误触发重试/告警压制 |
| 报表与文件出数 | 同业务日正常导入/处理/导出 | 并发压测 `POST .../diagnosis-harness/ranking` 至饱和 | 报表导出、文件交付与 `.chk` 完整性 100% 达标，零事务超时 |
| 事实卡独立可用 | `GET .../diagnosis-harness` P95 延迟 | 压测故障期间同步轮询 `GET .../diagnosis-harness` | 事实卡与必看项与对照组 100% 一致，P95 < 2s，故障恢复后并发槽位 100% 归还 |
| 紧急回退演练 | — | 压测中切 `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=false` 滚动重启 | 5 分钟内 `increase(batch_console_ai_diagnosis_requests_total{outcome="MODEL_RANKED"}[5m]) == 0` |

### 6.2 供应商数据留存、区域与出口白名单签审清单（AI-SEC-12）

| 核查项 | 要求 | 代码/配置现状 | 签审责任方与结论 |
|---|---|---|---|
| 数据零留存与不训练 | 供应商合同/API 协议明确提示词与响应零留存、不用于模型训练 | 仓内默认关闭外发与跨 Provider 切换（`failover-enabled=false`） | ⬜ 待安全/法务签审 |
| 区域与跨境合规 | 模型端点部署区域满足业务数据驻留要求 | 仅允许显式配置 `batch.console.ai.provider` / `openai-compatible.base-url` | ⬜ 待合规签审 |
| 出口网络白名单 | 仅开放已批准模型端点域名与 HTTPS 443 出口（K8s NetworkPolicy / 出口网关） | 应用层不自动跟随未批准备用供应商 | ⬜ 待运维/网络签审 |
| 密钥与预算护栏 | 独立受限 API Key 纳入密钥托管轮换；配置 `monthly-budget-usd` 与 `provider-rates` | 诊断排序与聊天统一走预留+实测/保守结算及 `settlement.failures` 告警 | ⬜ 待平台负责人签审 |

### 6.3 真实样本盲评与成本校准放行标准（AI-H04 / AI-RAG-02）

- **离线仓内基线（已固化）**：`ConsoleAiDiagnosisPairingBenchmarkTest` 对 `test-data/ai-diagnosis/golden-cases-v1.json` 全部 46 例执行配对回归，验证必看项 100% 保序、恶意输出 100% 拒收回退、故障降级 100% 与模板一致及实测预算结算闭环。
- **真实模型盲评放行门槛（待获批真实 API Key 与脱敏样本后执行）**：
  1. 固定事实快照与内置知识版本，对 ≥ 30 例脱敏真实故障样本盲评「纯模板 vs 模型排序」的首选命中率、误判率与排查耗时；
  2. 核对 Prometheus `batch_console_ai_budget_prompt_ratio`（均值应稳定在 `0.7..1.3`）与 `console_ai_monthly_usage` 实测账单，单次有效诊断成本在获批预算上限内；
  3. 仅当盲评收益显著且无新增安全/稳定性回归时，方可在试点租户开启 `ranking-enabled=true`。

---

## 关联文档

- [故障响应 Runbook](./incident-response.md)
- [特性开关索引](./feature-switches.md)
- [配置治理与生效边界](./config-governance.md)
- [凭据矩阵](./credential-matrix.md)
- [SLO / SLI 目录](./slo-sli-catalog.md)
- [Console API 协议说明](../api/console-api-protocol.md)
