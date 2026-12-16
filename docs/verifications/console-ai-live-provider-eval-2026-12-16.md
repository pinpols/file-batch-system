# Console AI 真实模型评测、预算校准与本地联调验证（2026-12-16）

> 验证日期：2026-12-16
>
> 仓库基线：`file-batch-system` `main@dceff077d`（Spring AI 2.1.0 / Spring Boot 4.2.0 / Java 25.0.2）
>
> 真实模型 Provider：`openai-compatible`（`providerName=deepseek`，`model=deepseek-v4.1-flash-economy`，实际响应模型标识 `deepseek:deepseek-v4-1-flash-economy-261017`）
>
> 验证层级：**本机真实外部模型 API 实测 + 本机 Docker（PostgreSQL 17 / Valkey / MinIO / Kafka）+ 本地 `batch-console-api`（`profile=local`）**；不替代目标环境 15 分钟对照压测（`AI-REL-03`）及安全/法务/运维人工签审（`AI-SEC-12` / `AI-AUDIT-1`）。

---

## 1. 总结结论

| 验证维度 | 对应待办 | 结果 | 关键实测数据 |
|---|---|---|---|
| 60 例黄金集诊断排序真实模型评测 | `AI-H03` / `AI-H04` | **校验闭环通过；建议生产维持默认关闭** | 60 例中 46 例单/零可选项零调用短路；14 例进入模型排序，**校验通过 10/14（71.4%）**，**安全回退模板 4/14（28.6%，全为 `UNKNOWN_SUPPORT_REF`）**，必看项保序 **14/14（100%）**，仅 **1/10** 改变可选顺序；延迟 P50 `5.80s` / P95 `16.28s`（2/14 超过默认 `8s` 超时） |
| 字符估算 vs 真实 Token 预算校准（无工具调用） | `AI-RAG-02` | **PASS（落在 §6.3 `0.7..1.3` 门槛内）** | 诊断排序（`n=14` 英文 JSON）：`ratio` 均值 **`1.022`**（`0.997..1.061`），`meanAbsDev=8.2`；纯对话（`n=5` 中英混合）：`ratio` 均值 **`0.991`**（`0.939..1.023`），`meanAbsDev=3.6` |
| 本地 `batch-console-api` 流式聊天 + RAG + 工具调用 + 审计 + 成本冒烟 | `AI-RAG-02` / `AI-COST-1` / `AI-DEC-1` | **主链路可用；暴露 2 项真实运行缺口** | 1) 真实流式 SSE（555 行）、工具调用（`getClusterDiagnostics`）、RAG 引用（`07-cluster-stuck.md`、`06-failure-root-causes.md`）与审计入库（`batch.console_ai_audit_log`）均正常；<br>2) **缺口 A（工具调用轮次 Token 放大）**：带工具定义与 1 次工具回环时 `batch_console_ai_tokens_total{type="prompt"}=11231`，`batch_console_ai_budget_prompt_ratio=2.497`（超出 `0.7..1.3`）；<br>3) **缺口 B（自定义 provider 未配费率）**：`providerName=deepseek` 审计记录为 `cost_status=UNPRICED`，本地未配置 `monthly-budget-usd` 与 `provider-rates.deepseek` 时 `console_ai_monthly_usage` 为 0 行 |

---

## 2. 实测明细

### 2.1 诊断 Harness 60 例黄金集真实模型配对评测（`AI-H03` / `AI-H04`）

通过复用生产装配类（`OpenAiChatModel` / `ChatClient`、`SpringAiDiagnosisRankingAdapter`、`DefaultConsoleAiDiagnosisOrchestrator`、`DefaultDiagnosisRuleEvaluator`、`BuiltInDiagnosisKnowledgeCatalog`、`DiagnosisProjectionBuilder`、`DiagnosisRankingValidator`、`ConsoleAiTurnBudgetTelemetry`），对 `test-data/ai-diagnosis/golden-cases-v1.json` 全量 60 例执行「纯模板基线 vs 真实模型排序」对照（单次排序超时放宽至 `20s` 以观测完整延迟尾部，同时统计超过默认 `8s` 阈值的比例）：

- **样本分流**：总样本 `60` 例；`46` 例因 `optionalChecks <= 1` 被编排器零调用短路（零外部费用）；`14` 例进入真实模型排序。
- **调用与校验结果**：
  - 模型调用成功返回可解析 JSON：`14/14`
  - `DiagnosisRankingValidator` 校验通过（`degraded=false`）：`10/14`（`71.4%`）
  - 校验拦截并安全回退模板（`degraded=true`）：`4/14`（`28.6%`），降级原因全部为 `UNKNOWN_SUPPORT_REF`：
    - `OB-01`（`OUTBOX`）：`7893ms`
    - `OB-06`（`OUTBOX`）：`18692ms`
    - `PV-03`（`PROVIDER_AND_VALIDATOR`）：`5376ms`
    - `PV-05`（`PROVIDER_AND_VALIDATOR`）：`6252ms`
  - 必看项（`mandatory=true`）保序率：`14/14`（**`100%`**），零伪造检查项泄露，零未捕获异常。
  - 可选项相对模板发生重排：`1/10`（仅 `FC-01` 从 `[C1, C2, C3]` 重排为 `[C2, C1, C3]`，耗时 `7605ms`）。
- **延迟与 Token 消耗**：
  - 延迟（ms）：`min=3558`、`p50=5802`、`avg=7473`、`p95=16283`、`max=18692`；超过默认 `8000ms` 超时阈值 `2/14`（`14.3%`）。
  - Token 消耗：`totalPrompt=5393`（均值 `385`）、`totalCompletion=8175`（均值 `584`）。
- **试点决策建议（支撑 `AI-H04` / `AI-DEC-3`）**：
  - 在 `deepseek-v4.1-flash-economy` 上，诊断排序每次平均消耗约 `969` tokens、增加 `5.8s`（P50）至 `16.3s`（P95）延迟，有 `28.6%` 因 `UNKNOWN_SUPPORT_REF` 回退模板，而有效重排比例仅 `1/14`（`7.1%`）。
  - **结论**：生产环境应继续保持 `batch.console.ai.diagnosis.ranking-enabled=false`，优先交付零模型调用的事实卡；若后续再评估开启，需先收紧 `SpringAiDiagnosisRankingAdapter.SYSTEM_PROMPT` 对 `evidenceRefs` 仅限 `E*` 事实 ID 的强约束并压低输出长度，再用真实值班工单做人工盲评。

### 2.2 Token 预算估算偏差校准（`AI-RAG-02`）

按 `ConsoleAiTurnBudgetTelemetry` 现行估算系数（CJK `1.0` / Latin & 空白 `0.25` / 其余 `0.5`）对照真实 provider 返回的 `usage.promptTokens`：

1. **诊断排序载荷（`n=14`，英文 JSON）**：
   - `batch.console.ai.budget.prompt.ratio`：`min=0.997`、`mean=1.022`、`max=1.061`（§6.3 门槛 `0.7..1.3`：**PASS**）
   - `meanAbsDev`：`8.2` tokens（均值 `prompt=385`、`completion=584`）
2. **纯文本运维对话载荷（`n=5`，中文为主 + 英文/SQL/代码标识符）**：
   - 逐条实测：
     - `#1`：`est=136` / `actualPrompt=137` / `completion=814` / `ratio=1.007` / `12109ms`
     - `#2`：`est=134` / `actualPrompt=136` / `completion=1416` / `ratio=1.015` / `19969ms`
     - `#3`：`est=132` / `actualPrompt=135` / `completion=1591` / `ratio=1.023` / `22748ms`
     - `#4`：`est=148` / `actualPrompt=144` / `completion=1061` / `ratio=0.973` / `15961ms`
     - `#5`：`est=132` / `actualPrompt=124` / `completion=1508` / `ratio=0.939` / `20842ms`
   - 汇总：`ratio` `min=0.939`、`mean=0.991`、`max=1.023`（§6.3 门槛 `0.7..1.3`：**PASS**）；`meanAbsDev=3.6` tokens；延迟 P50 `19.97s`。
3. **带工具调用的完整 Console AI 流式聊天（`n=1`，见 §2.3）**：
   - Prometheus 实测 `batch_console_ai_tokens_total{type="prompt"}=11231`，`batch_console_ai_budget_prompt_ratio=2.497`（`deviation_abs=6733`）。
   - **根因**：`ConsoleAiTurnBudgetTelemetry` 只估算单轮文本 prompt，不计入 `ConsoleAiTools` 工具 schema 定义以及 Spring AI 触发工具调用（`getClusterDiagnostics`）后的多轮累计 `promptTokens`。
   - **后续改进方向**：不修改纯文本字符系数（纯文本已接近 `1.00`）；对带工具调用的聊天指标，建议后续按「是否触发工具调用」打 tag 或在预算校准文档中明确将工具 schema + 工具回环的 `~2.5x` 放大因子纳入成本预算上限。

### 2.3 本地 `batch-console-api` 全链路冒烟（`AI-COST-1` / `AI-DEC-1`）

启动本地 `batch-console-api`（`--server.port=18089`、`SPRING_PROFILES_ACTIVE=local`、`BATCH_REDIS_HOST=127.0.0.1`、`BATCH_CONSOLE_READ_REPLICA_ENABLED=false`、`BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=true`、`BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_TIMEOUT=15s`），以 `admin` 登录后执行实测：

- `GET /api/console/ai/capabilities`：`200 SUCCESS`，返回 `imageInput=true`、`maxImages=4`、`maxImageBytes=5242880`、`maxTotalBytes=12582912`。
- `POST /api/console/ai/chat/stream`（`tenantId=default-tenant`，带 `Idempotency-Key` 与 `X-XSRF-TOKEN`）：
  - 完整返回 `555` 行 SSE：`event:started` → `MODEL_GENERATING` → `TOOL_CALL (getClusterDiagnostics)` → `delta` → `completed`。
  - 实时工具调用成功拉取租户集群快照并给出只读排查步骤，正确引用知识库文档 `07-cluster-stuck.md`、`06-failure-root-causes.md`，无越权写操作建议。
- 审计与指标验证：
  - `batch.console_ai_audit_log` 写入 `1` 条记录：`prompt_decision=APPROVED`、`prompt_tokens=11231`、`completion_tokens=925`、`cost_status=UNPRICED`，`prompt_preview` / `response_preview` 均为空（符合默认不留原文隐私约束）。
  - `/actuator/prometheus` 正常暴露 `batch_console_ai_requests_total{decision="approved"} 1.0`、`batch_console_ai_tokens_total{type="prompt"} 11231.0`、`batch_console_ai_tokens_total{type="completion"} 925.0`、`batch_console_ai_budget_prompt_ratio_*` 与 `batch_console_ai_budget_prompt_deviation_abs_*`。
- 成本入账缺口验证（`AI-COST-1`）：
  - `GET /api/console/ai/cost-summary` 返回 `requestCount=0`、`monthlyBudgetUsd=0`，`batch.console_ai_monthly_usage` 为 `0` 行。
  - **原因**：使用 `openai-compatible` 且自定义 `providerName=deepseek` 时，默认配置未提供 `batch.console.ai.cost.provider-rates.deepseek`（因此审计标记 `cost_status=UNPRICED`），且本地未启用非零 `monthly-budget-usd`。上线或开启预算治理前，必须为自定义 `providerName` 显式配置单价费率与月预算上限并核对账单。

---

## 2.4 提示词收紧后的二次实测对照（2026-12-16）

针对 §2.1 中 `4/14` 因 `UNKNOWN_SUPPORT_REF` 回退模板及平均 `584` completion tokens 偏高的问题，收紧 `SpringAiDiagnosisRankingAdapter.SYSTEM_PROMPT`（显式限定 `evidenceRefs` 仅允许 `facts[].id` / `findings[].id` 且包含 `requiredRefs`，禁止写入 `matchedKnowledgeRefs`/业务码/检查项 ID，并限制 `reason` < 20 词），在同模型（`deepseek-v4.1-flash-economy`）同 60 例黄金集复测：

| 指标（14 例多可选项入模样本） | 优化前 | 优化后 | 变化 |
|---|---|---|---|
| `DiagnosisRankingValidator` 通过率 | `10/14`（`71.4%`） | **`14/14`（`100.0%`）** | `+28.6%` |
| `UNKNOWN_SUPPORT_REF` 降级 | `4/14`（`28.6%`） | **`0/14`（`0.0%`）** | 清零 |
| 必看项（`mandatory=true`）保序 | `14/14`（`100%`） | **`14/14`（`100%`）** | 保持 100% |
| 超过默认 `8s` 硬超时 | `2/14`（`14.3%`） | **`0/14`（`0.0%`）** | 清零 |
| 延迟 P50 / P95 / Max | `5.80s` / `16.28s` / `18.69s` | **`3.47s` / `5.16s` / `6.22s`** | P95 降低 `68%` |
| 均值 Completion Tokens | `584` | **`308`** | 降低 `47.3%` |
| `budget.prompt.ratio`（门槛 `0.7..1.3`） | 均值 `1.022`（`0.997..1.061`） | **均值 `1.000`（`0.982..1.033`）** | `meanAbsDev=3.4` tokens |
| 可选项发生重排 | `1/14`（`FC-01`） | **`4/14`（`FC-01`、`FC-02`、`FC-06`、`OB-06`）** | `+3` 例 |

> 同步补充了 `.env.example`、`application.yml` 与 `docs/runbook/console-ai-diagnosis-harness.md` §4.4 关于 `openai-compatible` 自定义 `provider-name`（如 `deepseek`）费率回落及带工具调用多轮 prompt 放大（`~2.5x`）的口径说明。

### 2.5 `AI-COST-1` 真实计费入账与月预算耗尽拦截复测（2026-12-16）

针对 §2.3 暴露的 `UNPRICED` 缺口，在本地 `batch-console-api`（`18089`）传入非零 `openai-compatible` 费率（`input=0.28`、`output=0.42` USD / 1M tokens）分两轮实测：

1. **真实计费结算闭环（`monthly-budget-usd=1.00`）**：
   - 发起 `POST /api/console/ai/chat/stream`（`tenantId=default-tenant`），返回 `135` 行 SSE（`modelName=deepseek:deepseek-v4-1-flash-economy-261017`，引用 `05-operations.md`、`10-engineering-governance.md`、`02-status-and-enums.md`、`03-error-codes.md`）。
   - `batch.console_ai_audit_log` 写入 `cost_status=PRICED`、`prompt_tokens=5162`、`completion_tokens=147`、`estimated_cost_usd=0.00150710`（精确吻合 `5162×0.28e-6 + 147×0.42e-6 = 0.00150710`）。
   - `batch.console_ai_monthly_usage` 与 `GET /api/console/ai/cost-summary` 同步入账：`request_count=1`、`prompt_tokens=5162`、`completion_tokens=147`、`estimated_cost_usd=0.00150710`、`reserved_cost_usd=0.00000000`（预留额度 100% 释放）。
2. **月预算耗尽拦截（`monthly-budget-usd=0.0010`，低于已消耗 `0.00150710`）**：
   - 同租户再次发起 `POST /api/console/ai/chat/stream`，服务端在模型外发前立即拦截并返回 SSE `event:failed`（`{"code":"RATE_LIMITED"}`），零外部模型调用。
   - `batch.console_ai_monthly_usage` 保持原值不变（`request_count=1`、`reserved_cost_usd=0.00000000`，零预留泄漏）。

---

## 3. 尚未闭环的外部项

以下事项无法通过本机单机 API Key 闭环，维持待外部环境/人工签审状态：
- `AI-SEC-12`：供应商零留存/地域合规/出网 `NetworkPolicy` 与密钥轮换人工签审。
- `AI-AUDIT-1`：生产环境审计留存期、历史预览清理与查询权限合规确认。
- `AI-REL-03`：目标压测环境 15 分钟「AI 关闭对照组 vs 故障注入实验组」SLO 对照留证。
- `AI-COST-1`（剩余部分）：为 `openai-compatible` 自定义 provider 补齐真实单价费率与供应商账单对账，以及目标环境并发限流/预算耗尽实测。
