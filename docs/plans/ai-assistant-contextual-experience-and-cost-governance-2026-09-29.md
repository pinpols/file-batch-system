# Console AI 助手全局入口与领域/成本治理改造方案

- **状态**：后端会话、数据保护、配额预留、费用估算和结构化来源名称已实现；配对前端已接全局入口、会话体验和来源展示，游标分页已完成本地真实 HTTP 浏览器联测；本地开发项已收口，受控试点与生产治理证据仍待外部环境验收
- **范围**：`file-batch-system` 后端与配对仓库 `batch-console` 前端
- **依据**：ADR-045、当前 AI 聊天/审计实现与 2026-09-29 代码核对

## 当前复核结论（2026-10-01）

本文不是“AI 从零未实现”的说明。当前后端已经具备一套受控基线：默认关闭、认证/RBAC/租户校验、领域与安全拒答、上下文脱敏、RAG、只读工具、请求限流、模型调用超时、有界并发、provider 错误降级、token 指标以及审计哈希/有限预览。

当前本地代码交付已收口。以下仅为外部环境、运营或合规验收，不应重新登记为本地开发待办：

- 完成响应已返回去重后的结构化知识库来源名称，配对前端已展示来源；不返回检索片段、相似度或提示词，也不新增来源持久化；
- staging 中的真实 provider 费用核验、预算阈值校准及并发/失败演练；应用估算不等于供应商账单对账；
- 审计原文预览是否批准开启及既有预览数据的合规处置；新请求默认不再写预览，历史预览按既有审计保留策略处理；
- 与上述边界对应的完整端到端联测和受控试点证据。

后端会话与消息正文使用平台 AES-GCM/KMS 服务加密后入库；持久化默认关闭，开启时必须配置保留天数且安全旁路模式下拒绝运行。费用单价按部署配置，按 provider 返回 token usage 估算；月预算按租户原子预留，实际费用超出预留时会计入当月已用额并阻止后续超预算准入。未配置有效费率时费用状态为 `UNPRICED`，若配置月预算则启动校验失败。

2026-10-01 分页补充：`GET /api/console/ai/conversations/page` 返回 `PageResponse` 游标页，游标以 `updated_at` 与 `id` 共同定位，服务端按租户、所有者和未过期状态过滤；旧数组列表接口保持兼容。无效游标返回参数错误，不得退回第一页。页面大小仍由服务端配置上限约束。本地独立服务与配对前端浏览器经真实 HTTP 验证 23 条会话的 20+3 翻页、无重复和末页状态；专用数据已清理，不代表外部 provider 或完整受控试点验收。

因此，后续不得重复建设已有的 AI 基础链路或来源引用；只针对上述环境与治理证据立项。外部 provider CI、Spring AI 升级、上线判定和 Phase 3 写操作仍按本文后续决策保持不做或暂缓。

## 1. 目标与边界

Console AI 应帮助用户处理批量调度系统内的问题，例如任务失败诊断、文件治理、工作流、告警和平台运维。它不是通用聊天产品，不回答与本系统无关的问题，也不通过对话执行写操作。

目标：

- 从 Console 任意业务页面打开助手，询问当前对象或系统内问题。
- 回答范围由服务端执行的领域门禁、RBAC、租户隔离和配额共同约束。
- 无关、越权或模糊问题在调用聊天模型和 embedding provider 之前拒绝。
- 为用户提供可恢复的会话体验，同时明确审计、内容保留和外部模型数据传输策略。
- 将模型费用限制在可配置、可观测且故障时有上限的范围内。

非目标：

- 通用问答、开放互联网搜索或代替通用个人 AI 助手。
- AI 自主重跑任务、改配置、审批、写数据库或执行任意工具命令。
- 将所有页面 DOM、表单内容或用户可见数据自动发送给模型。
- 引入独立向量数据库；当前规模继续使用内置知识文档和进程内向量索引。

## 2. 当前实现基线

- 后端 AI 默认关闭，调用要求已认证且命中配置的用户或角色；前端 `/system/ai-chat` 路由当前限制为 `ADMIN`。
- Prompt 范围判断优先命中批量平台专有短语；通用词 `task`、`file`、`job`、`docker` 单独出现不再放行。该规则仍是保守的词面门禁，不替代授权、配额或人工质量评估。
- AI 调用有每租户、每用户每分钟调用上限；Redis 异常时速率限流仍为 fail-open。后端另有按 UTC 月份、租户原子预留的费用预算，不替代 Redis 速率限流，也不提供日预算。
- 后端支持版本化上下文和可选服务端会话：持久化默认关闭，启用后要求保留期配置且禁止安全旁路；会话归属按租户和操作者校验，消息 AES-GCM 加密后存储并有删除/过期清理能力。配对前端已接入会话恢复、删除与成本摘要；在持久化关闭的环境里仍只保留页面内状态。传入不存在、过期或非当前操作者所有的会话 ID 均返回 `NOT_FOUND`，不隐式重建，也不通过错误码泄露会话存在性；历史读取遵循相同口径。
- `batch.console.ai.audit` 写入 `batch.console_ai_audit_log`。每次请求记录租户、用户、session/request/trace、分类、决策、模型、token 用量、费用估算状态和 SHA-256；prompt/response 原文预览默认关闭，仅在显式配置时为新记录保存最多 512 字符。
- RAG 文档来自应用 classpath Markdown；文档片段和 embedding 索引驻留在进程内存，不进入数据库。首次构建索引时会调用配置的 embedding provider；聊天请求也会把 prompt、允许的上下文和检索片段发送给配置的聊天 provider。
- 费用按部署配置的 provider 单价和模型返回 token usage 估算；没有有效费率时标记 `UNPRICED`。估算不是供应商账单，预算预留使用输入字节上界与最大输出 token 估算，真实单价校准和供应商账单对账须在受控 staging 完成。
- 以上行为以当前代码为准。历史审计预览仍受原有留存策略约束；本次只确保新请求默认不存原文，并提供成本/token 字段，不自动清理历史预览。

## 3. 目标交互

桌面端提供固定、低干扰的全局 AI 图标；点击后从右侧打开可收起的助手面板。移动端改为全屏面板或底部抽屉，不遮挡关键操作。保留完整 AI 页面用于会话管理和审计查询，不把浮层做成唯一入口。

浮层提供两种明确入口：

- **询问当前页面**：只传页面类型、租户标识和经白名单定义的业务对象 ID；后端重新授权并读取最小必要数据。
- **询问批量系统问题**：只接受系统领域问题，不附加当前页面数据。

回答展示直接相关的数据来源或 Console 深链，区分实时查询结果、知识文档依据和模型推断。来源缺失或证据不足时明确说明无法确认。回答应保持可复制、可读的 Markdown/代码块格式。

全局入口仅对有 `AI_ASSISTANT_USE` 能力的用户显示；前端隐藏入口不是安全边界，后端每次请求仍需校验用户、角色、租户和具体查询权限。首期沿用现有受控角色白名单，不默认向所有登录用户开放。是否扩展到 `TENANT_ADMIN` / `TENANT_USER` 作为单独授权决策。

## 4. 服务端能力链

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  U[页面上下文 / 全局入口] --> A[认证、AI 权限与租户校验]
  A --> Q[速率、并发与成本预算]
  Q --> S{领域与安全门禁}
  S -->|拒绝| L[审计原因]
  S -->|允许| C[上下文白名单与权限复核]
  C --> R[租户内只读检索 / 工具]
  R --> M[指定 provider / 模型]
  M --> P[会话回复]
  P --> L
```

实现约束：

- **费用顺序**：先认证和权限，再进行请求大小检查、速率/配额准入和领域门禁；明显越界请求不调用聊天模型、embedding 模型或工具。越界尝试仍可记录最小审计元数据，但不存完整输入。
- **领域门禁**：关键词只作低成本初筛。建立明确的允许意图类别（系统使用说明、任务/文件/工作流诊断、告警与只读运维、配置文档导航）；使用经过标注的测试集验证拒绝边界。模糊请求默认拒绝或要求用户补充系统对象/场景。不能依赖系统提示词作为授权机制。
- **提示注入防护**：用户文本、页面上下文和知识库内容均视为不可信输入。模型提示词约束属于纵深防护，工具本身还要独立验证权限和参数。
- **只读能力**：工具按当前用户权限和租户范围执行；只提供明确登记的查询工具，不提供通用 SQL、shell、HTTP 任意访问或写接口。AI 提出的重跑/变更建议仍由用户在现有受控流程中操作。
- **上下文最小化**：请求采用版本化 DTO，只允许 `pageType`、业务对象类型/ID及少量白名单字段。后端以当前认证上下文重读数据，不信任前端提交的租户权限、状态或完整页面文本。敏感字段和凭据进入模型前必须脱敏或拒绝。
- **模型出口**：provider/模型通过部署配置显式允许；显示当前数据可能发送到组织批准的模型服务。OpenAI-compatible 地址需纳入出口域名/网络策略治理；不因失败静默切换至未经批准的 provider。

## 5. 会话、审计与数据库方案

聊天体验需要可续接，但会话记录和安全审计应分开设计、分开授权。

已落地的数据边界（字段与约束以迁移定义为准）：

| 数据 | 建议保存方式 | 访问/保留要求 |
|---|---|---|
| 用户会话 | `batch.console_ai_conversation`，V218；复合主键 `(tenant_id, id)`，记录所有者、上下文版本与过期时间 | 服务端按租户和所有者校验；持久化默认关闭，启用时配置保留期；删除和过期清理由服务端执行 |
| 会话轮次 | `batch.console_ai_turn`，V218；租户复合外键关联会话，`(tenant_id, conversation_id, turn_no)` 唯一 | 消息正文在应用层经 AES-GCM/KMS 加密后保存；只在授权后解密返回 |
| 月度用量 | `batch.console_ai_monthly_usage`，V218；主键 `(tenant_id, billing_month)` | 原子维护月预算预留及实际费用估算；启用租户 RLS；估算不等于供应商账单 |
| 安全/成本审计 | `batch.console_ai_audit_log`，V11 创建、V217 增加清理索引 | 记录 request/trace、用户、模型、分类/决策、token、费用状态和内容哈希；新请求原文预览默认关闭，显式开启时最多 512 字符；审计保留期限单独治理 |
| 知识文档 | 继续由版本控制的 `ai-knowledge/*.md` 维护 | 发布前检查敏感字段；纳入模型数据出口策略 |
| RAG embedding | 继续进程内构建和缓存，不写业务数据库 | provider 调用、错误和重新构建应可观测；不得记录向量请求正文 |

表字段以 V218 为准，核心字段如下：

- `console_ai_conversation`：`tenant_id`、`id`、`owner_user_id`、标题、上下文版本、`next_turn_no`、创建/更新时间及 `expires_at`。
- `console_ai_turn`：`tenant_id`、`id`、`conversation_id`、`turn_no`、加密的提问/回答、状态、模型/决策元数据、token 用量和创建时间。
- `console_ai_monthly_usage`：租户、账期、预算预留和实际费用估算等聚合值，不保存提示词或回答正文。
- 唯一约束和外键须体现租户边界；所有列表、详情、续接、删除查询都必须同时过滤租户和所有者/授权范围。

对话上下文从服务端读取最近若干条消息，并按字符上限截断；不能只因客户端传入相同 `sessionId` 就认为拥有该会话。会话持久化默认关闭；开启时由部署方显式配置 1..3650 天保留期。用户可删除自己的会话，后台按小时清理过期会话。会话正文在数据库字段中只保存 AES-GCM/KMS 密文，按租户和操作者校验后才解密返回；安全旁路模式禁止启用会话持久化。默认不应将审计预览视为会话存储。

## 6. 成本和滥用防护

- 保留每租户/用户 RPM 限流，另加最大并发模型调用数、单请求输入/上下文/输出 token 上限。
- 增加每用户与每租户的日/月 token 或费用预算，并支持租户级关闭、告警阈值和运营报表。具体数值由受控试点的实际费用校准，不在本方案里臆造。
- AI 配额状态不可用时必须有硬上限：优先 fail-closed；若业务批准 fail-open，则进程内熔断/预算必须有界，并通过 provider 侧预算作为最后一道闸。不能仅依赖 Redis RPM。
- 模型请求设置超时、并发舱壁、输出 token 上限和可观测的 provider 错误分类；重试必须限次，避免失败时费用放大。
- 指标至少包括按租户/用户聚合的调用数、输入/输出 token、费用估算、越界拒绝率、限流/预算拒绝数、provider 错误/耗时和工具调用数；指标标签不得包含 prompt、用户输入、完整租户名或敏感对象 ID。
- 对拒绝请求也限制输入体积并执行速率控制，避免用拒绝路径耗尽 CPU/日志/审计存储。

## 7. 分阶段实施

### Phase 0：策略和事实对齐（本地实现已完成）

- 决定哪些角色可用、是否向租户角色开放、会话是否持久化、消息/审计保留期和模型出口允许清单。
- 修正 AI 集成计划、数据库注释和审计说明中“仅保存哈希、不存原文”的漂移；准确记录当前会保存最多 512 字符的 prompt/response 预览。
- 固化系统问题类别、越界拒绝语义、用户告知文案和数据处理说明。

### Phase 1：服务端范围门禁与费用硬控制（本地实现及自动化验证已完成）

- 实现领域意图决策契约和明确的拒绝路径，拒绝请求不触发 embedding/聊天模型/工具。
- 增加 token 上限、并发限制、日/月预算、Redis 故障策略及 provider 预算配置。
- 对当前 `domainKeywords` 设计基准测试集，防止把单个通用词当放行授权；覆盖提示注入、编码/混合语言、引用文本和无关问题夹带系统关键词。
- 明确工具每次调用的租户、角色、资源权限校验与审计证据。

### Phase 2：多轮会话和数据治理（本地实现及真实 PostgreSQL 验证已完成）

- 落地会话/消息持久化表、租户/所有者隔离、游标历史查询、删除/过期清理和权限测试。
- 服务端按会话加载有限历史；拒绝任意跨用户/跨租户 session 续接。
- 将原文预览从安全审计中移除或改为经批准的显式可配置内容保留；默认审计仅存元数据/哈希/成本信息。
- 迁移前评估已有审计预览的保留、清理和兼容展示行为；避免历史表数据因字段删除而无计划丢失。

### Phase 3：全局浮层和上下文体验（配对前端实现及本地 HTTP/浏览器验证已完成）

- 前端实现全局入口、桌面侧栏、移动端全屏/抽屉、会话切换/新会话/恢复、停止生成和错误重试。
- 支持当前页面上下文快捷提问，但仅发送允许的类型/ID；UI 明示 AI 获取的上下文和数据来源。
- 呈现来源深链、实时数据时间、证据不足状态、越界拒绝和成本/配额耗尽提示。
- 仅对后端授权的能力展示入口；访问拒绝时展示产品级说明而不是通用错误。

### Phase 4：受控试点和扩面（待外部环境验收，不属于当前本地代码待办）

- 先对管理员/审计员白名单启用，观察越界拒绝、成本、响应质量、工具权限和数据留存。
- 通过验收后按租户和角色灰度；支持立即关闭 AI 功能和 provider 的运维开关。
- 每次扩充知识文档、工具或允许角色都经过安全与费用复核。

## 8. 验收标准

- 建立系统内、系统外、模糊、提示注入、跨租户、越权对象、超限输入等分层用例；离线集对每类给出目标通过率和已知误拒上限。
- 明显越界/未授权/预算耗尽请求的模型、embedding 和工具调用计数均为 0；该断言通过可注入 fake provider 的集成测试验证。
- RPM、并发数、输入/输出 token、日/月预算均有服务端测试；Redis 不可用时不会无限制调用外部模型。
- 工具查询不能越出租户或用户资源权限；伪造页面上下文、对象 ID、session ID 不得读取未授权数据。
- 多轮会话能在刷新后恢复；不能跨租户/用户恢复；删除和保留期限可由自动化测试验证。
- 审计 UI 不暴露未经授权的消息正文；prompt/response 的保存内容、范围、保留期限与文档、数据库注释一致。
- Console 桌面/移动端、键盘操作、弹层不遮挡关键页面控件通过前端 E2E 与可视检查。
- Provider 超时、限流、预算耗尽、RAG 不可用、知识库未命中和模型拒答都有明确状态；相关 token/成本和拒绝指标可观测。

## 9. 主要风险与控制

| 风险 | 控制 |
|---|---|
| 范围门禁误放行，导致通用问答和费用消耗 | 领域意图测试集、低置信拒绝、拒绝前零 provider 调用、日/月硬预算 |
| 全局上下文泄露越权数据 | 后端重读并按用户权限过滤；前端上下文不作为授权事实；跨租户反向测试 |
| 会话持久化增加敏感数据留存 | 会话与审计分表、最小化内容、加密/权限/删除/保留期限先行 |
| provider 发送内部文档/业务信息出域 | 模型出口 allowlist、数据分级提示、租户部署策略和请求脱敏 |
| 浮层遮挡任务操作或干扰密集控制台 | 低干扰 launcher、可收起、页面级隐藏规则、移动端单独布局与 E2E |
| Redis/Provider 故障导致费用失控或用户体验不确定 | AI 专用故障策略、进程内上限、provider 预算、可解释拒绝和降级 |

## 10. 当前实现参考

- 配对前端聊天与审计：`../batch-console/src/views/system/AiChat.vue`
- 配对前端 AI 路由权限：`../batch-console/src/router/index.ts`
- 配套前端实施方案：`batch-console` 仓库的 `docs/engineering/ai-assistant-frontend-implementation-plan.md`
- 范围门禁：[ConsoleAiPromptGuard.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/service/ConsoleAiPromptGuard.java)
- 调用、审计预览和成本限流：[DefaultConsoleAiApplicationService.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/DefaultConsoleAiApplicationService.java)
- RAG 内存索引：[ConsoleAiKnowledgeBase.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/ConsoleAiKnowledgeBase.java)
- 审计表：[V11__create_console_ai_audit_log.sql](../../db/migration/V11__create_console_ai_audit_log.sql)
- 会话、轮次与月度用量表：[V218__console_ai_conversations_and_cost_usage.sql](../../db/migration/V218__console_ai_conversations_and_cost_usage.sql)
- 审计保留索引：[V217__index_console_ai_audit_retention.sql](../../db/migration/V217__index_console_ai_audit_retention.sql)
- 既有边界：[ADR-045-console-ai-ops-assistant.md](../architecture/adr/ADR-045-console-ai-ops-assistant.md)
- 2026-12-11 垂直领域排错上下文、结构化诊断契约与防刷 Token 护栏：
  - 新增 [ConsoleAiObjectContextResolver.java](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/ConsoleAiObjectContextResolver.java)，支持在 `pageContext.{objectType, objectId}` 传入白名单对象（`WORKFLOW_RUN` / `JOB_INSTANCE` / `DEAD_LETTER`）时，仅使用当前认证租户通过只读服务二次校验拉取实态快照（作业实例附带近期执行日志摘录，死信任务附带错误类与原因）；跨租户或不存在对象静默返回空，不泄露存在性。
  - 在 `AiChatResponse` 扩展向后兼容可选字段 `diagnosis`（`AiDiagnosisSummaryResponse` / `AiDiagnosisEvidenceResponse` / `AiDiagnosisActionResponse`），同步更新 `docs/api/console-api.openapi.yaml`；在 `ConsoleAiTools` 新增只读工具 `getWorkflowRunProgress`，支撑模型侧回答「卡在哪里、依据是什么、下一步去哪查」。
  - `ConsoleAiPromptGuard` 在范围裁决阶段剥离 `[Reference file: ...]` 附件块（全量仍走敏感词与长度门禁），阻止无关提问夹带日志附件绕过 `REJECTED_SCOPE`；图片上传增加角色白名单（`ROLE_ADMIN` / `ROLE_OPERATOR` / `ROLE_TENANT_ADMIN`）与单日硬上限（`uploadLimitPerDay=20`），并在 `/capabilities` 中对无权限角色自动收起图片上传入口。
