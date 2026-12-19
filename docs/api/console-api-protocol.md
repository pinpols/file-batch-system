# Console API 协议

本文是面向控制台前端的可读契约。
API 契约发生变化时，请同步更新本文档与 [console-api.openapi.yaml](./console-api.openapi.yaml)。

## Changelog

| 日期       | 变更摘要                                                                                                                                      |
|------------|-----------------------------------------------------------------------------------------------------------------------------------------------|
| 2026-12-19 | **文件人工入站分片上传与断点续传**：新增 `GET /api/console/files/{fileId}/chunks`、`PUT /api/console/files/{fileId}/chunks/{chunkIndex}` 与 `POST /api/console/files/{fileId}/chunks/complete`（`ADMIN_OR_TENANT_ADMIN`，保留原有 `PUT /content` 小文件直传），支持基于对象存储暂存前缀的幂等分片上传、断点查询与流式合并落盘；同步更新 OpenAPI 与配对前端。 |
| 2026-12-18 | **文档站两级路径鉴权**：`GET /api/console/auth/check` 接入 `X-Original-URI` 与 `DocsAccessPolicy`，对 `/docs/*` 静态文档站实施两层路径鉴权（产品用户指南与站点运行静态资源对所有已认证用户放行，研发/架构/运维/压测目录仅平台角色 `ROLE_ADMIN`/`ROLE_AUDITOR` 放行，未授权及路径穿越返回 `403`）；同步更新 OpenAPI。 |
| 2026-12-16 | **新增配置发布差异、运行日报交接诊断、结构化有效性反馈与单租户 AI 治理汇总（H08–H11）**：新增 `GET/POST /api/console/ops/config-releases/{releaseId}/diagnosis-harness(/ranking)`（`ADMIN_OR_TENANT_ADMIN_OR_AUDITOR`）、`GET/POST /api/console/ops/daily-handover/diagnosis-harness(/ranking)`、`POST /api/console/ops/diagnosis-harness/feedback`（`Idempotency-Key` + 受控枚举评级/原因码 + 脱敏 `snapshotRef`，零自由文本，V401 强制租户 RLS）与 `GET /api/console/ops/diagnosis-harness/summary`（`ADMIN_OR_TENANT_ADMIN_OR_AUDITOR`，单租户估算费用、反馈质量与审计裁决聚合，不含提示正文或技能细节）；内置知识扩充至 30 条（`KB-11-*`/`KB-12-*`）。同步更新 OpenAPI 与配对前端。 |
| 2026-12-14 | **新增死信任务与文件/DQ 确定性诊断 Harness（AI-H05 完结）**：新增 `GET/POST /api/console/ops/dead-letters/{deadLetterId}/diagnosis-harness(/ranking)` 与 `GET/POST /api/console/ops/files/{fileId}/diagnosis-harness(/ranking)`，补齐死信与文件/DQ 受控事实、确定性规则、只读检查项与 `KB-09-*`/`KB-10-*` 知识，并将离线黄金集扩充至 60 例。 |
| 2026-12-14 | **新增工作流运行确定性诊断 Harness（AI-H05 首期）**：新增 `GET /api/console/ops/workflow-runs/{workflowRunId}/diagnosis-harness`（纯只读、零模型调用、零预算预留）与 CSRF + `Idempotency-Key` 保护的 `POST /api/console/ops/workflow-runs/{workflowRunId}/diagnosis-harness/ranking`，返回工作流状态与节点聚合受控事实、确定性规则发现、只读检查项与 `KB-08-*` 知识引用，响应结构与作业实例诊断 Harness 一致。 |
| 2026-12-13 | **诊断 Harness 排序入口改为 CSRF 保护的 POST（安全整改）**：`GET /api/console/ops/job-instances/{instanceId}/diagnosis-harness` 收敛为纯只读事实卡，移除 `rankingRequested` 查询参数，保证零外部模型调用、零预算预留与零业务状态变更；新增 `POST /api/console/ops/job-instances/{instanceId}/diagnosis-harness/ranking`（`scenario` 可选，必填 `Idempotency-Key`）触发受门控的候选排序，最多一次外部模型调用并预留租户月度预算，由 Console `CookieCsrfTokenRepository` 双提交 CSRF 保护且缺失幂等键返回 400，响应结构与 GET 一致。同步更新 OpenAPI 与配对前端调用。 |
| 2026-12-12 | **Console AI 诊断 Harness 只读入口（AI-H01 / AI-SEC-01）**：新增 `GET /api/console/ops/job-instances/{instanceId}/diagnosis-harness`，支持可选 `scenario`（`JOB_FAILED`/`JOB_STUCK`）与 `rankingRequested`（默认 `false`，首期 fail-closed 零外部模型调用）；按认证租户与角色分级裁剪深度集群事实（`CLUSTER_DEEP` 仅 `ROLE_ADMIN` 可见），返回结构化授权事实、规则发现、必看/可选检查项与本地知识引用，同步更新 OpenAPI。 |
| 2026-12-12 | **Console AI 会话分享与技能路由**：新增 `POST/GET /api/console/ai/conversations/{conversationId}/shares`、`DELETE .../shares/{shareToken}` 与 `GET /api/console/ai/shares/{shareToken}`，仅当前用户可分享本人未过期会话；分享有效期默认 7 天、最长 30 天且不超过会话过期时间，读取按当前租户隔离并只返回分享时的只读快照。新增 `GET /api/console/ai/knowledge/{source}` 读取内置知识库 Markdown 文档。同步更新 OpenAPI。 |
| 2026-12-11 | **控制台系统状态**：`GET /api/console/system/status` 提供维护、依赖健康与近期状态事件。接口响应与字段以 OpenAPI 为准。 |
| 2026-12-11 | **扩展** `POST /api/console/ai/chat/stream` SSE 事件契约：新增向后兼容的可选 `status` 事件（`{phase, step, targetType?, targetId?}`），在对象上下文解析、只读诊断工具调用与模型生成阶段推送进度，不影响 `started`/`delta`/`completed`/`failed` 既有语义，同步更新 OpenAPI。 |
| 2026-12-11 | **新增** `GET /api/console/reports/excel/job-instances`、`/workflow-runs`、`/operation-audits`、`/alerts`：按租户及日期/状态参数导出作业运行实例、工作流运行、操作审计与告警事件 Excel；`operation-audits` 仅 `ADMIN_OR_TENANT_ADMIN_OR_AUDITOR` 可访问，同步更新 OpenAPI。 |
| 2026-12-10 | **新增** `POST /api/console/scheduler/pause-tenant` 与 `POST /api/console/scheduler/resume-tenant`（`ADMIN_OR_TENANT_ADMIN`，按 `tenantId` 批量暂停/恢复租户触发器并记录操作审计），同步更新触发器代理 JSON 契约与 `menu.yml` 侧栏菜单结构。 |
| 2026-12-03 | **认证契约文档对齐**：Console 使用 HttpOnly JWT Cookie，受保护的写请求携带 CSRF 请求头，浏览器 EventSource 使用一次性票据。 |
| 2026-12-02 | **Worker 阶段进度**：文件进度查询、Pipeline 快照/SSE 和 Job 执行快照新增可空字段 `checkpointRows`、`checkpointUpdatedAt`、`lastAdvanceAt` 和 `milestone`。`rowsProcessed` 取当前尝试的实时计数或成功产出，续跑计数另读 `checkpointRows`。`lastHeartbeatAt` 只表示实际接收心跳的时间。未知分母保持空值；各类型含义见[阶段进度](../design/pipeline-stage-progress-display.md#6-worker--step-支持矩阵)。 |
| 2026-11-29 | **修复** `ConsoleReportExcelController` 4 个 Excel 导出查询入口（`audits`/`workers`/`outbox-retries`/`outbox-deliveries`）补齐 `@Valid` 激活 `@ValidTenantId`/`@Size` 约束，`ConsoleApiExceptionHandler` 补齐 `HandlerMethodValidationException` → `400 VALIDATION_ERROR`；路径与响应结构不变。 |
| 2026-11-28 | **新增** `PATCH /api/console/workflow-definitions/{id}/active-run-limit`（1..64，默认 1，仅 `ADMIN_OR_TENANT_ADMIN`），列表与详情响应新增 `maxActiveRunsPerBizDate`；降额遇高号活跃槽返回 409 可重试冲突，并记录操作审计。 |
| 2026-11-14 | **新增** `GET /api/console/tasks/{taskId}/execution-audit`：返回任务派单期生效参数（含 shell 命令、SQL 文本）与执行结果，已脱敏；仅 ROLE_ADMIN、ROLE_AUDITOR（BIZ-20261113-02）。 |
| 2026-11-14 | **权限收紧**：`GET /api/console/queries/outbox-retries`、`/outbox-deliveries`、`/catch-up-approvals` 及 `GET /api/console/stream/outbox-retries/events`、`/outbox-deliveries/events` 改为 `ADMIN_OR_TENANT_ADMIN`，与菜单和移动端路由一致；ROLE_AUDITOR、ROLE_TENANT_USER 返回 403。路径、参数与响应不变（ARCH-20261113-09）。 |
| 2026-11-14 | **权限收紧**：`GET /api/console/queries/operation-audits` 增加 `@PreAuthorize(ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)`，与菜单「操作审计」一致；TENANT_USER 调用返回 403。路径、参数与响应不变；`/queries/audits`（文件审计）不变（ARCH-20261113-09）。 |
| 2026-11-12 | 文档更正：`X-Operator-Id` 不是操作人身份来源，服务端忽略该请求头，写操作与审计一律使用认证身份（`ConsoleRequestContextFilterTest`、相关 E2E 已覆盖伪造头被忽略）。服务端行为不变。 |
| 2026-11-08 | **P1-A Stage 1 包结构收尾**：Controller 与查询/响应契约迁入 `domain.<ctx>` 包，新增 config 上下文；HTTP 路径、请求/响应字段、鉴权、状态码与 wire schema 均不变。 |
| 2026-11-03 | `/auth/me` 菜单的中文展示名称与控制台当前菜单对齐；路径、角色与授权规则不变。控制台根据后端返回的路径收口可见性，再使用本地词条显示中英文。 |
| 2026-11-01 | 批量日重放的区间和单日审批保留必填 `approver` 查询参数以兼容既有客户端，实际记录和重试使用当前认证管理员身份。 |
| 2026-11-01 | **配置批操作原键回查**：租户复制和作业包创建/导入增加管理员只读回查；按原目标顺序返回已确认回执和未知项，不重新执行。历史操作、无键请求和试运行不保证可查询。 |
| 2026-10-28 | Dry-run L3 的 SQL 参数只做静态检查；数据库执行计划因规划阶段可能产生副作用而停用，合法 SQL 返回 `EXEC_SQL_PLAN_UNAVAILABLE`，不报告计划通过。对象存储与 HTTP 探测按各自规则执行。 |
| 2026-10-27 | 复制在读写前拒绝源目标重合；复制/预览/矩阵拒绝空集合元素，类型解析使用固定Locale。Workflow导入使用精确编码，升版后仍拒绝同码创建，配置包每编码仅含当前最高版本及图。 |
| 2026-10-27 | 配置包复制/导出/差异按完整集合读取，普通列表200条上限不变；作业矩阵支持展示范围外显式基准并保持响应展示范围。同步原请求/收据、日志分页、初始化必填目标及九类配置说明按当前实现修正。 |
| 2026-10-26 | **配置同步原请求核对与目标校验**：新增管理员专用 `GET /api/console/config/sync/requests/status?tenantId=`，请求头携带原导入的 `Idempotency-Key`，返回 `{found,audit}`；未找到仅表示尚未观察到，不能推断未执行。RUNNING 审计仍通过原 `/logs/{logId}/reconcile` 核对目标回执，不重新导入。配置同步和批量初始化的目标列表拒绝 null、空串与空白，HTTP 400，校验发生在审计和目标写入之前。 |
| 2026-10-26 | **Workflow 集合参数错误**：创建请求与 `/full` 嵌套定义的 `nodes`、`edges` 元素不允许为 null，按现有参数校验返回 HTTP 400，写服务不执行；缺省列表、合法图、版本和编辑锁契约不变。 |
| 2026-10-26 | **旧 Pipeline 定义 API 退役与 Worker 认领结果安全投影**：按 ADR-048 的全新数据库协调切换，移除旧 `/pipeline-definitions` 与查询路由，统一使用 Workflow 定义契约。`GET /api/console/workers/{workerCode}/claimed-tasks` 仅返回任务运行摘要，响应不再包含 `taskPayload`、`resultSummary`、`errorMessage` 或 `tenantId`；租户授权、任务状态和现有摘要字段保持原口径。 |
| 2026-10-25 | **Job 时限策略按运行资格评估**：MANUAL 定义也可预先保存启动宽限和完成规则；绝对钟点与相对窗口互斥，取消钟点时显式 `completionDeadlineEnabled=false`。保存/导入不以旧调度类型限制资格；独立手工运行无计划/就绪依据时不判断迟到。列表完成启用标记反映已配置规则，`DEPENDENCY` 分类纳入非 Cron 且配置了就绪规则的定义，列表与计数保持一致。 |
| 2026-10-25 | **Workflow 根级时限策略**：新增 `GET/PUT /api/console/workflow-definitions/{id}/monitoring-policy`。根级三类阈值与 Job 策略独立；读取沿用 Console 角色，写入限管理员或租户管理员。PUT 完整替换；零阈值/空完成钟点关闭对应规则，返回策略生效时刻。完整通知及解除验收进度见[专项计划](../plans/job-workflow-sla-completion-plan-2026-10-25.md)。 |
| 2026-10-16 | **统一 Workflow 图写入契约**：移除无版本、无设计锁的 `PUT /api/console/workflow-definitions/{id}`；创建仍走 POST，所有图更新统一走 `/full`，必须取得设计锁并提交 `expectedVersion`，服务端按租户和原版本 CAS 更新并追加版本快照。schedule-only 更新仍使用独立版本 CAS。 |
| 2026-10-14 | **Workflow 调度配置进入定义契约**：Workflow create/full update/detail 增加 `scheduleType`、`scheduleExpr`、`timezone`、`triggerMode`、`calendarCode` 和 `dependsOnJobCode`。字段缺省时更新保留已存调度；显式 `MANUAL` 可清除表达式。版本历史快照同时保存新调度字段，V241 前的快照保留 null，不伪造历史调度。Trigger 权威数据源仍未切换，Job 调度字段暂作兼容来源。 |
| 2026-10-12 | **维护冻结与实例排空收口**：全冻结期间 `ROLE_ADMIN` 仅保留非写诊断旁路，普通业务写请求仍返回 503；Orchestrator `/internal/orchestrator/drain/enable` 暂停当前实例的 Trigger Launch Kafka listener，`disable` 恢复消费，不影响 OpenLineage listener。 |
| 2026-10-11 | **控制台管理列表分页补齐**：告警路由、资产新鲜度策略和配置同步日志列表统一支持分页查询，响应使用既有 `PageResponse` envelope；筛选参数与租户隔离语义保持不变。 |
| 2026-10-11 | **租户配置包 Excel 场景化导入**：增加场景模板、上传、预览、逐行修订、授权应用与幂等写入契约；平台资源分配和运行监控阈值不由租户配置包控制，配置快照在实例创建时固定。预览返回的一次性 `previewToken` 绑定预览内容和内部租户配置修订号；逐行修订必须提交当前 token 并取得新 token，Apply 必须提交最新 token。配置在预览后发生变化时 Apply 返回冲突，用户需重新预览；内部修订号不作为租户填写或维护的配置字段。 |
| 2026-10-09 | **Console OIDC 单点登录与身份绑定**：新增 provider 能力查询和管理员维护 OIDC subject 到本地账号的绑定端点；登录采用授权码 + PKCE，身份映射后仍按本地账号状态、租户和角色签发平台 JWT Cookie，不直接信任 IdP 角色。OIDC 按部署配置启用，既有本地登录路径保持不变。 |
| 2026-10-29 | **文件详情与投递查询敏感值脱敏**：文件详情的存储路径、JSON 元数据，以及派发列表和回执别名的投递目标与错误消息，在只读响应中遮蔽已识别凭据；存储记录及上传下载所用原始路径不变。 |
| 2026-10-29 | **血缘证据敏感值脱敏**：两个 lineage 查询的文件存储路径、投递目标、错误消息及嵌套元数据中的已识别凭据在响应中脱敏；数据库原始记录不变。字段名、数据类型与租户范围不变，不能将展示值作为原始凭据使用。 |
| 2026-10-07 | **固定契约与有限域治理**：普通 `POST /api/console/jobs/trigger` 继续返回实例号字符串，`dryRun=true` 继续返回校验对象；OpenAPI 补录这两个既有分支，Java 使用封闭类型而不是 `Object`。Trigger 列表与操作改为固定 DTO，列表租户范围由登录权限决定，移除 spec 中实现不接收的必填查询参数。Pipeline 列表字段与 Lineage 的 snake_case 证据行、camelCase 结果版本和空值规则保持不变；文件 `metadata_json` 规范为动态 JSON 对象，不再暴露 JDBC 驱动封装。路径、权限、状态机和错误码不变。 |
| 2026-10-07 | **弃用 `GET /api/console/my-workers/count`**：前端已停止调用，后端与 OpenAPI 暂保留兼容并标记 deprecated；`GET /api/console/my-workers` 列表端点、权限和租户隔离保持不变。 |
| 2026-10-04 | **Pipeline 实时进度并发语义修复（公开契约不变）**：内置 Worker 心跳增加可选 `pipelineProgress[]`，按 task/pipeline/stage 隔离并发任务；orchestrator 新增内部 pipeline 聚合查询，Console 公开 `GET /api/console/queries/pipeline-progress?pipelineInstanceId=` 的路径与响应外形不变。移除旧 SDK 标量字段及 Console/internal 的 workerCode 查询入口；前端现有 pipelineInstanceId 查询不变。 |
| 2026-10-03 | **账号批量开户**：新增模板、预检、逐行修正、原子提交和操作查询端点；提交响应的一次性初始密码不进入操作查询或预览存储。仅管理员和租户管理员可操作，按角色和租户范围校验；单账号和批量开户都要求租户角色绑定 ACTIVE 业务租户、平台角色绑定 `system`。批次操作查询支持可选 `targetTenantId` 过滤，`user.batchCreate` 审计以 `requestId` 作为 `user_batch_operation` 聚合键。 |
| 2026-10-01 | **Console AI 图片输入**：新增图片能力查询、上传、状态查询、内容读取与草稿删除端点；`AiChatRequest` 增加 `clientTurnId` 和 `attachmentIds`，会话轮次响应增加附件元数据。图片仅在 AI、持久化及模型图片能力三重开关启用时可用，按租户和操作者隔离并受大小、数量、速率、配额与保留期限制。 |
| 2026-10-01 | **AI 来源与运行态分页契约收口**：`AiChatResponse` 增加 `sources[]`，每项仅含来源名称，不返回检索片段或相似度；文件 Pipeline、步骤、分发与错误查询增加最长 128 字符的 `keyword`，步骤查询增加 `pipelineInstanceId/stageCode`。Job Step 与 Workflow 定义列表同步补齐实现中已有的状态、名称、类型和版本筛选参数。路径、权限、租户隔离和分页 envelope 不变。 |
| 2026-10-01 | **Console AI 统一流式对话**：`POST /api/console/ai/chat/stream` SSE（`started`、`delta`、`completed`、`failed` 事件）及同租户、同操作者的 `POST /api/console/ai/chat/stream/{requestId}/cancel` 成为唯一聊天入口；删除旧 `POST /api/console/ai/chat` JSON 接口。复用原有鉴权、幂等、限流、预算、会话和审计。 |
| 2026-10-01 | **动态能力与使用统计权限收口**：`GET /api/console/auth/me` 新增 `capabilities`，`AI_ASSISTANT_USE` 同时受 AI 总开关和用户/角色白名单控制；使用统计查询仅允许 `ROLE_ADMIN`、`ROLE_AUDITOR`、`ROLE_TENANT_ADMIN`，并在运行监控菜单下提供独立路径。 |
| 2026-10-01 | **Console AI 会话游标分页**：新增 `GET /api/console/ai/conversations/page?cursor&limit`，返回当前租户和操作者未过期会话的 `PageResponse`；按 `updatedAt` 和 `id` 稳定倒序，非法游标返回参数错误。旧数组列表接口保持兼容，单页大小仍由服务端配置上限约束。 |
| 2026-09-30 | **Console AI 会话与费用治理 API**：`AiChatRequest` 增加 `contextVersion=v1` 和仅含 `pageType/objectType/objectId` 的白名单上下文；新增当前操作者会话列表、会话轮次分页、会话删除及租户 UTC 月度估算费用摘要接口。聊天审计响应新增 token、估算 USD 和计价状态字段。会话默认关闭，启用后正文以 AES-GCM/KMS 密文存储并按租户/操作者隔离，必须配置保留期；费用为 provider 用量与运维费率的估算，不是供应商账单对账。 |
| 2026-09-30 | **控制面治理能力补齐（后端）**：新增共享数据库维护状态版本与 CAS、维护期响应版本字段和实际降级来源响应头；新增租户级操作使用率日聚合查询 `GET /api/console/queries/usage-summary`。新增字段和端点均为后端加法，不改变既有路径、鉴权和租户隔离语义。AI 审计成本/保留配置、容量告警和运行证据脚本属于运维治理，不新增前端必需字段。 |
| 2026-09-28 | **Result version/readiness BFF 内部治理（wire 不变）**：`ConsoleResultVersionController` 仅去除 web 层直接暴露 `RestClient` 类型，仍通过 `OrchestratorInternalRestClient` 转发到既有 `/internal/orchestrator/result-versions/*`。`/api/console/result-versions`、`/effective`、`/{id}`、`/{id}/promote`、`/{id}/reject` 的路径、请求参数、响应 schema、鉴权和 readiness/result_version 语义均不变；本条作为 readiness 相关 Controller 变更的文档同步证据。 |
| 2026-09-28 | **运维预览接口授权与契约**：新增 `POST /api/console/file-templates/naming-preview`，按当前租户和导出 Worker 共用的命名解析器返回最终文件名；`GET /api/console/system/cron-preview` 改为正式角色可访问，不再匿名开放。 |
| 2026-09-27 | **用户账号列表状态筛选**：`GET /api/console/users` 新增可选 `enabled` 布尔查询参数；启用/禁用状态由后端分页查询过滤，避免前端仅筛选当前页导致结果遗漏。 |
| 2026-09-27 | **6 个启停接口显式状态化**：资源队列、批次窗口、业务日历、配额策略、告警路由和 Pipeline 定义统一改用 `PATCH /{id}/enabled`，使用 `EnabledPatchRequest { tenantId, enabled }`；旧 `POST /{id}/toggle?enabled=` 已删除。新入口复用原 application service，不改变权限、审计、租户和持久化语义。 |
| 2026-09-24 | **登录验证码安全收敛**：自建滑块挑战接口标记弃用并始终返回 404，不再签发会泄露答案的挑战；`provider=selfhosted` 改为启动失败，配置改用已接入的第三方 provider。登录请求的 `captchaToken` 仅使用已配置 provider 返回的凭据。 |
| 2026-09-23 | **Trace 诊断契约校正**：`GET /api/console/queries/trace-snapshot` 明确只接受完整 traceId 精确匹配（最多 128 字符），响应新增 `truncatedDomains`，标出因单领域 200 条快照上限而被截断的结果；安全过滤器生成的 401/403 响应同步返回 `X-Request-Id`、`X-Trace-Id` 与 `meta`。 |
| 2026-09-21 | **运营概览与 Outbox 重投契约对齐**：`GET /api/console/ops/summary` 允许菜单已开放的 `ROLE_TENANT_USER` 读取租户摘要；`ConsoleOutboxRetryLogResponse` 新增 `outboxEventId`，前端重投必须传关联的 `outbox_event.id`，不再误用重试日志自身 `id`。 |
| 2026-09-21 | **改密标志收敛为非阻断提醒**：`mustChangePassword=true` 仅提示用户尽快更新密码，不再限制页面访问或业务写操作；自助改密仍清除标志并使旧会话失效，生产环境仍拒绝使用内置默认密码启动。wire 字段与端点不变。 |
| 2026-09-21 | **Console 契约缺口补齐**：新增批次日重放 session 历史列表 `GET /api/console/ops/batch-day-replay/sessions`；认证 profile/token 补充 `mustChangePassword`；租户配置包示例模板支持重复 `scenarios` 多选参数；Webhook、自定义任务类型等既有响应收敛为精确 schema，运行路径与权限语义不变。 |
| 2026-09-20 | **租户配置包 Excel 友好度增强**：`GET /api/console/config/tenant-package/excel/guide` 返回 11 张配置表字段说明，包含必填、只读、类型、枚举、默认/留空行为、示例和适用范围；新增 `GET /api/console/config/tenant-package/excel/sample-template?scenario=ALL\|IMPORT\|EXPORT\|PROCESS\|DISPATCH\|ATOMIC\|WORKFLOW` 下载场景化示例模板。原 11-Sheet 全量模板、上传、预览、应用契约保持不变。 |
| 2026-09-02 | **工作流设计器全量保存保留 ADR-018 跨批量日依赖**：`WorkflowDefinitionSaveRequest.NodeItem` 与 `WorkflowDefinitionSaveNodeItem` 增加 `crossDayDependencies`、`crossDayDependencyTimeoutSeconds`。全量更新会删除并重写节点，原契约只读回这两个字段却不能回写，编辑后会丢失跨日依赖；现已贯通 DTO、MyBatis 写入和前端生成类型。未传 timeout 时保持数据库默认 86400 秒。 |
| 2026-08-27 | **租户配置治理闭环**：`POST /api/console/config/tenant-copy` 新增可选 `jobCodes`，非空时按 job 构建 dependency-aware 最小复制包；新增 `POST /api/console/config/tenant-copy/preview`、`POST /api/console/config/tenant-overlay/preview`、`POST /api/console/config/tenant-config-matrix`。preview 返回 add/update/unchanged/delete-candidate、环境特定 review 提示和每个目标租户的 `overlayBundle`；overlay 端点把 `sourceTenantId` 作为 base package，只返回目标租户相对基础包的差异；matrix 按同一 `jobCode` 比较 schedule/queue/window/calendar/template/channel 漂移。job 级 bundle 解析从旧 `bizType` heuristic 收敛为显式 `templateCode/channelCode` JSON 引用，旧 bizType 只在无显式 template/channel 引用时作为兼容兜底。 |
| 2026-08-26 | **Trigger 超时恢复查询**：新增内部只读 `GET /api/triggers/launch/status?tenantId`，要求复用原 `Idempotency-Key` 和 `X-Internal-Secret`，返回 `requestId/traceId/requestStatus/relatedJobInstanceId/instanceStatus/updatedAt` 最小投影。用于 POST 超时后的确定性查询，不改变异步 outbox/Kafka 链路，也不暴露原始参数和幂等键。 |
| 2026-08-21 | **命名与注释治理（wire 不变）**：Console tenant-package Excel、workflow/pipeline definition Controller 仅同步内部 service/fixture 命名与注释治理；HTTP 路径、请求/响应字段、鉴权、状态码和 OpenAPI schema 均不变。 |
| 2026-08-13 | **固定 Console 响应类型收敛（wire 不变）**：文件 channel/template/detail、文件 record detail、Kafka lag、通知/审批/诊断、实例与工作流操作等固定字段响应改由 record 承载；JSON 字段名、null 省略规则、路径、鉴权和状态码不变。文件详情的 `metadata_json` 仍保留为具名动态 JSONB 字段。OpenAPI 对三个文件详情端点由无类型 object 补为具体 schema。 |
| 2026-08-09 | **Console 层边界治理（无 API 变更）**：`ConsoleWorkflowDefinitionController` 依赖的 `WorkflowMermaidRenderer` 从 infrastructure 迁至 `domain.workflow.web.support`；`ConsoleConfigCacheController` 依赖的 `ConsoleConfigCacheInvalidationService` 从 `infrastructure.config` 迁至 `application.config`。HTTP 路径、请求/响应字段、鉴权、状态码与 wire schema 均不变。 |
| 2026-08-08 | **Sonar 静态治理无契约变化**：`ConsoleAuthController` 仅增加静态分析抑制注解，`ConsoleJobController.trigger` 仅将 `CommonResponse<?>` 收敛为 `CommonResponse<Object>`；HTTP 路径、请求/响应字段、鉴权、状态码和 wire schema 均不变。 |
| 2026-08-05 | **后端可读性治理**：Console Controller 及其依赖仅做显式类型和代码表达收敛；HTTP 路径、请求/响应字段、鉴权、租户边界和事务语义均不变。同步更新 OpenAPI 变更登记。 |
| 2026-08-04 | **测试数据清理事务边界收敛**：`DELETE /api/console/admin/test-data` 及 `/by-ids` 的 HTTP 路径、请求/响应字段、鉴权、审计和清理语义不变；Console 仅负责参数校验与委派，事务边界统一由 orchestrator 内部接口对应的服务承载。同步更新 OpenAPI 描述。 |
| 2026-08-03 | **Pipeline progress 响应类型化**：`GET /api/console/queries/pipeline-progress` 的 worker progress 代理由内部 `Map<String,Object>` 改为 `ConsolePipelineProgressItemResponse`，wire 字段 `workerCode/rowsProcessed/totalRowsHint/heartbeatAt` 保持不变；`totalRowsHint` 仍允许为 `null`。同步更新 OpenAPI 与桥接单测。 |
| 2026-08-03 | 有界上下文治理 Phase 16/17 仅调整内部 Java 依赖方向、共享 DTO/命令包位置和应用端口；Console REST 路径、请求/响应字段、鉴权、分页、租户和事务语义均不变。 |
| 2026-08-03 | 内部审计声明注解 `AuditAction` 移至 shared 横切包，供各领域 Controller 复用；HTTP 路径、请求/响应字段、鉴权和审计事务语义均不变。 |
| 2026-08-02 | `GET /api/console/queries/trace-snapshot` 响应新增 `timeline`：按 `occurredAt` 排序聚合 job instance、workflow、file pipeline、审计、execution log、outbox、alert 和 dead-letter 的只读诊断项。每项仅含 `source/eventType/referenceId/status/message/occurredAt/traceId`，不携带文件正文、SQL、请求头、密钥或下游响应；原有领域列表和查询语义不变。同步更新 OpenAPI 与前端生成类型。 |
| 2026-07-16 | **取证导出安全与资源边界收口**：`POST /api/console/forensic/export` 不再信任请求体 `requestedBy`，审计操作者统一取当前认证请求的 operator metadata；导出日期范围限制为最多 31 天、审计明细最多 100000 行。`GET /api/console/forensic/export/{exportId}/download` 改为流式转发 ZIP，避免 Console 将完整文件读入 `byte[]`；响应路径与二进制 wire 格式不变。 |
| 2026-07-13 | **修正 `GET /api/console/file-templates`(`listFileTemplates`)幽灵过滤参数**:删除后端根本不存在的 query 参数 `fileType`(Spring 静默忽略,前端传了也无过滤效果),补齐 `FileTemplateQueryRequest` 真实绑定的过滤字段 `templateName`/`templateType`/`bizType`/`keyword`(`templateCode`/`enabled` 本就正确保留)。仅改 OpenAPI + 本协议,后端未动;**前端需随后在 batch-console 仓 `gen:api` 重生成客户端并把 `?fileType` 调用切换到 `templateType` 等真实字段**。 |
| 2026-07-12 | **worker 执行可观测性 4 类后端缺口补齐(纯加法字段,前端契约不变)**:① **实时已处理行数服务端桥接**:`GET /api/console/queries/pipeline-progress?pipelineInstanceId=...` 的 `steps[].rowsProcessed` 语义增强——某 step 运行中且持久 `pipeline_progress.processed_count` 为空(未开 checkpoint)时,服务端按 `pipeline_instance.related_job_instance_id → job_instance → job_partition(RUNNING/RETRYING)` 解析当前 worker_code,再查 orchestrator 进程内 `PipelineStageProgressCache` 补上实时行数;桥接完全在服务端完成(前端仍按 pipelineInstanceId 查,不按 workerCode),cache 也无则保持 `null`。**不做 total/百分比**(`totalRowsHint` 仍恒 null,并由此前误coerce 的 `0` 修正为真 `null`,与 nullable schema 对齐)。② **当前文件名透出**:同端点 `data` 新增顶层 `fileId`/`fileName`(pipeline 级,一 instance 一文件,`left join batch.file_record`;EXPORT 等无源文件为 null),观测不再只有裸 fileId 数字。③ **FAILED 分区失败原因**:`ConsoleJobPartitionResponse` 新增 `errorCode`/`errorMessage`(nullable),来源为 `job_partition` LEFT JOIN LATERAL 该分区最近一次带错误的 `job_task`(不落分区表列、不加迁移、不涉 archive 对齐),非失败分区为 null。④ **作业入口→pipeline 观测跳转**:`ConsoleJobStepInstanceResponse` 新增 `relatedPipelineInstanceId`(nullable),由 `job_step_instance` 反查 `pipeline_instance.related_job_instance_id` 得到(文件类 job 才有值),让前端作业详情 step 进度列可跳转 pipeline 观测(此前硬编码 `—`)。全部为响应加法字段,`required` 不变;仅改 mapper 查询 + DTO + service 边界,无 controller path/入参变更、无 DDL 变更。 |
| 2026-07-11 | **Console Map 响应收敛批次 4(notification + workflow + file + rbac 域,收尾批次)**:共 23 处 `Map<String,Object>` 响应换类型化 record schema(字段名与历史 wire 一字不差,service 返回类型不动、仅 controller 边界 `from(map)` 转换,告警查询数据源 `ConsoleAiTools` 路径不变)。**转换**:notification 渠道/规则/投递日志(mapper 显式列,`snake_case` 键,`config_json/payload_json/error_args` 为 jsonb 原样透传的 `Object` 字段)+ 渠道测试结果(camelCase,`httpStatus/errorSummary` 键恒存在值可空)、alert-routing list/create/update(`alert_routing_config` 全列标量,按 `select *` 全列枚举一个 `snake_case` record 同服务三端点,list 缺省 `created_by/updated_by/is_deleted` 由 `NON_NULL` 省略)、event-catalog event-types/topics、workflow-runs 生命周期动作(cancel/terminate/pause/resume `{id,status}`、skip-node `{id,nodeCode,nodeStatus}`,编排内部代理透传)、pipeline-definitions list(`snake_case` 全列标量)、files/presign-upload(编排托管上传会话 9 固定 camelCase 字段)、auth public-key/stream-ticket、captcha config、api-keys create、tenants usage(系统参数缺失键由 `NON_NULL` 省略)。**保留 Map(合理保留)**:meta enums/pipeline-stages(字典名/流水线类型→列表的真动态键,additionalProperties)、file-channel/file-template list/get/create/update(宽 jsonb 配置表,get/create/update 走 `select *` 无法安全枚举,list 亦为同表 jsonb 全列透传,与批次3 保留同表详情一致)、governance settings(点分设置键→值动态映射)。OpenAPI 将对应 `CommonResponseObject`/`CommonResponseMapStringObject`/`CommonResponseString` 替换为具体 object/array schema;alert-routing 新增 `ConsoleAlertRoutingConfigResponse`(区别于 Excel 预览已有的 camelCase `ConsoleAlertRoutingResponse`)。breaking gate:object→object 澄清无 ERR;workflow-runs 动作 `string→object` 收窄进 path 白名单(同批次2 修正历史误声明)。**至此全仓 console `CommonResponse<...Map<...>>` 除上述合理保留项外清零。** |
| 2026-07-11 | **Console Map 响应收敛批次 3(observability + ops 域)**:dashboard(job-stats/trigger-stats/worker-load/alert-trend/sla-compliance/sla-report/execution-progress/tenant-usage)、system-parameters/value、cluster-diagnostic(聚合/shedlock/workers/outbox/terminal-children/instances)、config 审批(submit/detail/approve/reject 同构 detail)、ops kafka-lag、forensic export、queries workerCodes pipeline-progress 共 22 处 `Map<String,Object>` 响应换类型化 record schema(字段名与历史 wire 一字不差,service 仍返回 Map、仅 controller 边界转换,`ConsoleAiTools.getClusterDiagnostics` 读取路径不变)。**保留 Map(真动态/半结构化)**:job-stats `byStatus`(状态→计数动态维度键,additionalProperties)、instance-diagnosis `findings[].evidence`(逐 finding 异构负载)、admin/test-data 清理结果(表名→行数,已有 `CommonResponseTestDataCleanupResult`)、queries file-channel/template/record 详情(`select *` 宽表含 jsonb 列,snake_case 全列透传,原样 `CommonResponseObject`)。dashboard/kafka-lag 的 `Map<String,Object>` `CommonResponseObject` 替换为具体 object/array schema;forensic `CommonResponseMapStringObject` → `CommonResponseForensicExport`(与 orchestrator 实体 1:1,`downloadUrl` v0.1 恒 null 键保留)。breaking gate 无 ERR(object→object 澄清,不触发 batch2 的 string→object 白名单)。 |
| 2026-07-11 | **Console Map 响应收敛批次 2(job 域)**:instance 动作(cancel/terminate/pause/resume/partition cancel/retry/retry-failed)、batch-day 动作、batch-day-replay(session/preview/entry)、result-version、calendar/holiday、trigger/scheduler、job-bundle、batch-window、batch-trigger、dry-run-plan 共 38 处 `Map<String,Object>` 响应换类型化 record schema(字段名与历史 wire 一字不差,batch-window 保持历史 snake_case 键);dry-run-plan `summary` 保留 additionalProperties(真动态负载);12 条历史误声明 `CommonResponseString` 的端点修正为对象 schema |
| 2026-07-11 | **Console Map 响应收敛批次 1**:配置缓存、配置同步、资源队列、配额策略、配置依赖/版本差异、容量画像、资产分区 readiness、lineage 共 22 个响应由顶层 `Map<String,Object>` 改为固定 DTO；JSON 业务字段统一为既有前端已兼容的 camelCase，配置 payload 与 lineage 关联表行等天然半结构化字段仍保留在具名 DTO 字段内。OpenAPI 将对应 `CommonResponseObject` 替换为 13 组具体 response schema，`openapi-typescript` 可生成字段类型。breaking gate 同步精确放行“旧 data 无类型 → 新 data 明确 object/array”的纯契约澄清；明确类型之间的变化仍阻断。 |
| 2026-07-11 | **修正 `AiChatRequest` / `AiChatResponse` schema 与实现脱节**:`POST /api/console/ai/chat` 的请求与响应 schema 之前均与 Java DTO 脱节,现一并按 DTO 校正。**Request**(`AiChatRequest`):去掉后端不读的 `model/conversationId`,补 `sessionId`(多轮续接要传)与 `context`(`Map<String,Object>` → `additionalProperties`);`required` 由 `[tenantId, prompt]` 改为 `[prompt]`(DTO 仅 `prompt` 标 `@NotBlank`,`tenantId` 可由请求头携带,故请求体不强制)。**Response**(`AiChatResponse`):之前写的 `conversationId/model/promptTokens/completionTokens` 后端从不返回,真实返回的 `sessionId/promptCategory/promptDecision/modelName/refusalReason` 又缺失;现校正为 8 字段 `requestId/traceId/sessionId/promptCategory/promptDecision/modelName/answer/refusalReason`,`promptCategory`(PLATFORM/FILE_GOVERNANCE/WORKFLOW/OPERATIONS/OUT_OF_SCOPE)与 `promptDecision`(APPROVED/REJECTED_SCOPE/REJECTED_AUTH/REJECTED_DISABLED/REJECTED_SAFETY/FAILED)标 enum;`refusalReason` 标 `nullable: true` 且列入 `required`(DTO 无 `@JsonInclude(NON_NULL)`,APPROVED 时 Jackson 仍序列化 `refusalReason: null`,key 始终存在)。**此前 schema 从未与实现相符,属修正错 schema**——前端应传 `sessionId` 续多轮对话、据 `promptDecision` 判断是否被拒并展示 `refusalReason`,去掉对 `conversationId/model/tokens` 的依赖。仅改 OpenAPI + 本协议,Java DTO 未动。 |
| 2026-07-09 | **分页/仪表盘数据层收尾**:所有绑定 `PageQueryRequest` 的列表端点 `pageNo` 新增上限 `@Max(10000)`(共享参数 `PageNoQuery` 补 `maximum: 10000`),深翻页请改用 cursor(ADR-031);仪表盘 `job-stats/trigger-stats/alert-trend` 的 byStatus/byTriggerType/bySeverity 聚合由全史改为与同卡片 dailyTrend 相同的 `days` 时间窗(响应外形不变,数值语义变化,**请前端复核文案是否需标注"近 N 天"**)。 |
| 2026-07-09 | **console 写路径类型化(通知/重放/演练)**:`POST/PUT /api/console/notifications/channels[/{channelCode}]`、`POST/PUT /api/console/notifications/rules[/{ruleId}]`、`POST /api/console/ops/batch-day-replay/sessions[/preview]`、`POST /api/console/ops/dry-run/plan` 的 `@RequestBody` 由 `Map<String,Object>` 类型化为 DTO(`NotificationChannelUpsertRequest/NotificationChannelUpdateRequest/SubscriptionRuleUpsertRequest/BatchDayReplaySubmitRequest/DryRunPlanRequest`),**JSON 字段名与原 Map 消费键逐一相同,wire 不变**;OpenAPI 补齐 4 个通知端点的 request schema(原 `type: object` 自由体)。行为收紧点:缺失必填字段由服务内 4xx 提前为框架层 400(`@NotBlank`);dry-run `jobCode`、replay `calendarCode/bizDate/scope/reason/requestedBy` 现于 console 层校验(orchestrator 侧本就拒绝);渠道更新 body 不再接受 `channelCode`(路径参数为准,多传被忽略,原行为亦忽略)。 |
| 2026-07-02 | **API Key 撤销授权对称化**:`DELETE /api/console/api-keys/{id}` 由仅 `ROLE_ADMIN` 放宽为 `ROLE_ADMIN`+`ROLE_TENANT_USER`(与创建对称),path/请求/响应外形不变,仅授权矩阵变化。租户隔离由 mapper `WHERE tenant_id` 保证。修复"能建 key 不能撤销"的不对称安全洞。 |
| 2026-07-01 | **JOB asset freshness policy Console 管理闭环**:新增 `/api/console/asset-freshness-policies` 最小 CRUD: `GET` 列表、`POST` 按 `(tenantId,assetCode,assetType)` upsert、`GET /{id}` 查询、`PUT /{id}` 按 id 更新、`PATCH /{id}/enabled` 启停。当前只支持 `assetType=JOB`，字段与 `batch.asset_freshness_policy` 对齐:`assetCode/expectedByLocalTime/timezone/staleAfterSeconds/lookbackDays/severity/enabled`。该接口只管理 orchestrator freshness 扫描策略,用于产生 `ASSET_FRESHNESS_MISSING/STALE` 告警;明确不扩展为数据目录、字段级 lineage、MDM 或业务正确性裁定。 |
| 2026-06-30 | **BFS lineage file_record archive mirror**:`GET /api/console/lineage/result-versions/{id}` 的 path/响应外形不变，但文件证据在 `batch.file_record` 热表未命中时会回退查询 `archive.file_record_archive`。`coverage.sources.fileRecords` 可为 `ARCHIVE`，`knownGaps` 改为声明 hot/archive 均未命中；范围仅限 BFS 文件证据冷表，不处理对象存储生命周期、字段级 lineage 或记录级 lineage。 |
| 2026-10-29 | **BFS lineage 冷热文件和投递合并**：文件证据及投递回执合并热表与归档表并按 ID 去重。作业已归档时，同一文件优先展示归档快照；否则优先热文件；同一投递优先热记录。`coverage.sources.fileRecords` 和 `dispatchRecords` 在结果同时包含两处不同记录时为 `HOT_AND_ARCHIVE`；投递记录按 ID 降序保留最多 100 条。此项不改变对象存储生命周期或 Pipeline 列表回退逻辑。 |
| 2026-06-30 | **BFS lineage archive 冷表补证**:`GET /api/console/lineage/result-versions/{id}` 的 path/响应外形不变，但 orchestrator 证据链在热表未命中时会回退查询 `archive.result_version_archive`、`archive.job_instance_archive`、`archive.pipeline_instance_archive`、`archive.file_dispatch_record_archive`。`coverage.scope` 可能从 `BFS_HOT_TABLES` 升为 `BFS_HOT_AND_ARCHIVE`，并新增 `coverage.sources` 标明 `resultVersion/jobInstance/pipelineInstances/fileRecords/dispatchRecords` 来自 `HOT/ARCHIVE/NONE`。 |
| 2026-06-30 | **P2 容量画像 / cost profile**:新增只读 `GET /api/console/capacity-profile?tenantId&from&to&groupBy&limit`，Console 转发 orchestrator `GET /internal/orchestrator/capacity-profile`。`groupBy` 支持 `TENANT/JOB/WORKER`，返回 `rows/totals/coverage`，指标来自 `job_instance/job_task/file_record/pipeline_instance/pipeline_progress` 热表聚合，覆盖耗时、任务数、成功/失败数、关联文件大小、processedRecords、records/s、MB/s。2026-09-14 起新增 `wallClockDurationMs`，并行吞吐以“最早开始到最晚结束”的墙钟时间为分母；`totalDurationMs` 只保留为累计资源成本口径。接口明确 `scope=BFS_HOT_TABLES`，`coverage.knownGaps` 标注历史任务无 checkpoint、DB CPU/IO/WAL 仍以 benchmark/数据库监控为准；`coverage.rejectedScopes` 明确不做云账单分摊、跨平台 FinOps、业务金额成本裁定。 |
| 2026-06-30 | **批次日重放影响预览(P1-1)**:新增只读 `POST /api/console/ops/batch-day-replay/sessions/preview`，请求体复用 `BatchDayReplaySubmitRequest`，由 Console 转发 orchestrator preview；返回 `scope/totalCount/entries/resultVersionImpacts/warnings`，用于提交前确认会重跑哪些 job、会创建新 result_version 还是 promote 既有版本。preview 不创建 `batch_day_replay_session/entry`、不触发审批。同步修正 `batch_day_replay_entry` 唯一键:从旧 `(session_id,tenant_id,job_code)` 改为 source/result 级 partial unique，避免同 session 同 jobCode 多来源 entry 被 `ON CONFLICT` 吞掉，保证 preview 与实际执行影响范围一致。 |
| 2026-06-30 | **资产分区 readiness drill-down Console BFF(P0-1 后续)**:新增只读 `GET /api/console/asset-partitions/readiness?tenantId&jobCode&bizDate`，转发 orchestrator `GET /internal/readiness/job`，返回统一 Console envelope，`data` 包含 `ready/reason` 以及命中的 EFFECTIVE `assetCode/bizDate/partitionKey/businessKey/freshnessStatus/versionNo/jobInstanceId/payloadStorage/payloadRef`。Console 只做租户边界校验与响应包装，依赖裁决和最新版本语义仍由 orchestrator readiness/asset_partition 读模型负责，避免前端自行拼 result_version。 |
| 2026-06-30 | **BFS lineage 最小证据链(P1-4)**:新增只读 `GET /api/console/lineage/result-versions/{id}?tenantId=...` 与 `GET /api/console/lineage/effective?tenantId=...&businessKey=...`，由 Console 转发 orchestrator lineage 内部端点。返回 `resultVersion/jobInstance/pipelineInstances/fileRecords/dispatchRecords/coverage`，其中 `coverage.scope=BFS_HOT_TABLES`，并通过 `knownGaps` 明确热表证据缺失。范围限定为 BFS 管辖热表 forensic 查询，不做字段级/记录级 lineage、外部 catalog 或 OpenLineage facets 扩展。 |
| 2026-06-30 | **实例级 stuck diagnosis(P0-4 第一刀)**:`GET /api/console/ops/cluster-diagnostic/instances/{id}?tenantId=...` 新增只读诊断入口，返回 `healthy/instance/summary/findings[]`。finding 采用 `severity + reasonCode + message + suggestedActions[] + evidence` 结构，首批覆盖活跃实例无 partition/task、终态实例仍有活跃子节点、workerGroup 无 ONLINE worker、活跃任务 worker/心跳异常、实例相关 outbox 事件未终结。目标是运维不用 SSH 查库即可判断卡住原因；接口不做修复动作，恢复仍走既有 retry/cancel/outbox republish 等受控 API。 |
| 2026-06-30 | **调度快照补队列积压字段(P0-1 第二刀)**:`GET /api/console/scheduler/snapshot` 的 `queues[]` 加 `maxRunningPartitions/effectiveMaxRunningPartitions`、分区状态计数(`created/waiting/ready/running/retrying/queued/activePartitions`)、`oldestWaitingSeconds`、`tenantWaitingSharePermille`、`partitionSaturationPermille`、`bottleneckReason`。后端统计 queueCode 时优先读 `job_partition.input_snapshot.queueCode`，缺失再回退 `job_instance.queue_code`，避免 workflow 子任务被归到 workflow 自身队列。新增字段均为响应加法，旧前端兼容；前端重生成类型后可直接展示队列深度、等待年龄和瓶颈原因。 |
| 2026-06-29 | **文件模板映射草案 + plugin ref 透传修复**:`POST /api/console/file-templates/mapping-draft` 新增向导式草案接口,输入 `direction/schemaName/tableName/tenantColumn/conflictColumns/fields[]`,返回可直接带入 `FileTemplateCreate/UpdateRequest` 的 `fieldMappingsJson/queryParamSchemaJson/defaultQuerySql/warnings`。IMPORT 生成 `query_param_schema.jdbcMappedImport`,EXPORT 生成 `query_param_schema.sqlTemplateExport + export_data_ref=sql_template_export`。同时补齐 `FileTemplateCreateRequest` 的 `loadTargetRef/exportDataRef`,并修复 create/update service + MyBatis upsert 对 `file_template_config.load_target_ref/export_data_ref` 的真实透传;此前 update DTO/OpenAPI 已暴露字段但落库丢失。 |
| 2026-06-28 | **依赖感知 scheduled fire 配置面贯通**:`JobDefinitionCreateRequest`/`JobDefinitionUpdateRequest`/`TenantConfigBatchInitRequest.JobDefinitionSpec`/`ConsoleJobDefinitionResponse` 新增 `dependsOnJobCode`;tenant-package Excel `job_definition` sheet 新增可选列 `depends_on_job_code`(老模板缺列仍兼容,新列会做 job 引用校验);trigger Quartz `JobDataMap` 透传该字段以支持重启恢复;`dependsOnJobCode` 校验长度对齐既有列宽 `batch.job_definition.depends_on_job_code VARCHAR(64)`(V177,见 #594),`@Size`/`@Pattern`/OpenAPI `maxLength` 统一为 64;OpenAPI 与 batch-console 生成类型同步更新。 |
| 2026-06-24 | **登录防暴力破解 + 可插拔验证码(总开关默认 off)**:在既有 IP 限流之外补两层——账号/IP 维度失败退避 + risk-based 验证码,**不锁账号**(规避 account-lockout DoS,达阈值只升级为"该次登录要求验证码")。① `ConsoleLoginRequest` 新增**加法字段** `captchaToken`(可空,非机密,达阈值后才需带;加密登录路径下从外层请求透传)。② 新增 2 个公开端点(`security: []`,登录前可达):`GET /api/console/captcha/config`(下发 `{provider, siteKey, loginProtectionEnabled}`,绝不下发 secret)、`GET /api/console/captcha/challenge`(仅 self-hosted provider 签发一次性滑块挑战 `{challengeId, gap}`,其它 provider 返 404)。③ 验证码做成 `CaptchaVerifier` SPI(`@ConditionalOnProperty` 选装),v1 实装 `none`(默认,等效旁路)+ `selfhosted`(自建滑块:单次有效 + 服务端自算时序 + 位置容差);tencent/aliyun 为冻结的"加一个实现类"扩展点。④ 达阈值未过验证码 → HTTP 401 + `code=CAPTCHA_REQUIRED`(FE 据此弹验证码组件)。配置:`batch.console.login-protection.{enabled=false,fail-threshold=5,fail-window-minutes=15,backoff-step-millis=200,backoff-cap-millis=2000}` + `batch.console.captcha.{provider=none,...}`。**默认全关,对现有部署零影响**。设计见 `docs/design/console-login-bruteforce-protection.md`。新增 `ResultCode.CAPTCHA_REQUIRED`;单测 `LoginProtectionServiceTest`/`SelfHostedSliderVerifierTest`。 |
| 2026-06-22 | **租户配置包 Excel 预览出错行内联编辑**:① preview 响应(`TenantConfigPackageExcelPreviewResponse`)新增 `errorRows`(加法字段)——按 (sheet, rowNo) 聚合的出错行整行单元格值 + 该行所有问题,供前端在预览页内联编辑该行(免去“下 Excel→改→重传”)。② 新增 `POST /api/console/config/tenant-package/excel/preview/{uploadToken}/patch`(`TenantConfigPackageExcelPatchRequest{sheetName,rowNo,values}`):把改动的单元格合并进上传会话对应行(`rowNo-2`=列表下标,仅合并该行已有列键、未知键忽略、value 走与解析期一致的 trim),重校验后返回新预览。**不落库**——仍走原 apply 闸门(`invalid>0` 拒绝),会话仍按 token 持有(30min TTL)。权限 `ROLE_ADMIN\|ROLE_TENANT_ADMIN`(与 preview 一致)。openapi 新增 `TenantConfigPackageErrorRowDto`/`TenantConfigPackageExcelPatchRequest` schema;新增 `ConsoleTenantConfigPackageExcelPatchIntegrationTest`。 |
| 2026-06-21 | **后端术语专业化二次清理(无 API 语义变更)**:继续统一后端文档、脚本、代码注释与 OpenAPI 描述中的非正式术语,仅调整说明文字;不改 path/schema/DTO/校验逻辑。Controller 变更仅为注释文字调整,接口行为不变。 |
| 2026-06-21 | **后端注释/文档/脚本文案专业化清理(无 API 语义变更)**:仅清理 Controller 注释、OpenAPI 描述、运行手册、脚本注释与代码注释中的口语化、对话式表达,不改 path/schema/DTO/校验逻辑。OpenAPI 文件仅同步描述用语,接口行为不变。 |
| 2026-06-21 | **alerts 列表前后端筛选契约对齐(前端 P5 服务端分页前置 batch-3)**:`GET /api/console/queries/alerts` 修正 OpenAPI 的「双向漂移」并补真实时间过滤——原 yaml 文档化了 `acknowledged`/`startDate`/`endDate`(后端 DTO 根本没有、静默忽略),却漏写了后端真实支持的 `severity`/`status`/`alertType`(前端因此被迫端上局部过滤,只对当前页生效)。本次:① **后端新增** `startDate`/`endDate`(ISO date 或 datetime,按 `last_seen_at` 范围过滤,命中既有 `(tenant_id,last_seen_at DESC)` 索引);② OpenAPI 改为真实入参集合 `severity/status/alertType/traceId/startDate/endDate/pageNo/pageSize`,**移除** `acknowledged`(后端从不读;前端改为直接传 `status` 的 OPEN/ACKED/SUPPRESSED/CLOSED 真值,不再做 OPEN/非OPEN 二档 lossy 映射)。链路:`AlertEventQueryRequest`→`AlertEventQuery`(record 加 `fromTime`/`toTime`)→`ConsoleOpsQueryService.alertEvents`→`AlertEventMapper.xml`(select+count 同步)。`severity`/`status`/`alertType`/`traceId` 后端早已支持(本次只补文档可见性 + 时间范围)。`AlertEventIntegrationTest` 增 last_seen_at 时间范围用例。**前端配套**(batch-console):`alertsQuery.ts`/`AlertList.vue` 去掉 `acknowledged` 映射与 `applyLocalFilter`,severity/alertType/status/traceId/时间范围全部传后端 + ProTable 服务端分页。 |
| 2026-06-21 | **补录 6 组保存接口的 requestBody schema(消 FE 手写 DTO 漂移)**:`POST/PUT` 的 queues / batch-windows / calendars / quota-policies / file-templates / file-channels 共 12 个端点,原 yaml requestBody 是匿名 `type: object`,前端因此只能手写 payload 类型、存漂移风险。本次按既有 Java DTO(`ResourceQueueCreate/UpdateRequest`、`BatchWindowCreate/UpdateRequest`、`CalendarSaveRequest`、`QuotaPolicySaveRequest`、`FileTemplateCreate/UpdateRequest`、`FileChannelCreate/UpdateRequest`)补齐 10 个 named schema 并把 requestBody 接到 `$ref`。**纯文档补录**:controller/DTO/校验逻辑一字未改,只是把一直存在的入参契约写进 OpenAPI,使前端可 `gen:api` 直接复用、消除手写漂移。沿用本仓既有惯例(同 `JobDefinitionCreateRequest`)不声明 `required`(运行期由 Bean Validation `@NotBlank`/`@ValidResourceCode` 强制)。`check-console-openapi-paths.py` 通过(356 routes)。FE 跟进 PR 做 `gen:api` + 替换 `governance.ts`/`system.ts` 手写类型。 |
| 2026-06-21 | **catch-up 待审列表补服务端筛选参数(前端 P5 服务端分页前置)**:`GET /api/console/queries/catch-up-approvals` 新增两个可选 query 参数:① `bizDate`(ISO yyyy-MM-dd,精确匹配 `trigger_request.biz_date`,`@Pattern` 校验,mapper `cast(#{bizDate} as date)`);② `keyword`(大小写不敏感 `ilike` 模糊匹配 `request_id`/`job_code`/`trace_id` 任一,≤128)。两者覆盖前端 `CatchUpApprovalsTab`/`MCatchUp` 唯二的跨页筛选维度(status 维度后端恒为 `ACCEPTED`,前端 enum 退化为 no-op,无需后端参数)。同时**补录 OpenAPI 既有漂移**:该端点原 yaml 漏写 `jobCode`/`requestId`/`cursor`(DTO 一直支持)且重复列了 PageNo/PageSize,本次一并补齐为真实入参集合。纯加法、向后兼容,不动响应 schema。动机:前端此前端上全量拉取 + 端上筛选(`fetchAllPageItems` 4000 截断隐患),迁服务端分页需后端先支持业务筛选参数,否则筛选会退化成「仅当前页生效」。详见 `docs/backlog/client-side-aggregation-pagination.md`。 |
| 2026-06-21 | **approvals 待审列表补服务端筛选参数 keyword + requesterId(前端 P5 服务端分页前置 batch-2)**:`GET /api/console/queries/approvals` 新增两个可选 query 参数:① `requesterId`(精确匹配 `approval_command.requester_id`,前端 `?requester=me` 入口);② `keyword`(大小写不敏感 `ilike` 模糊匹配 `approval_no`/`requester_id`/`target_type`/`target_id` 任一,≤128)。这两个是前端 `GeneralApprovalsTab` 仅有的、后端原本不支持的跨页筛选维度(status→approvalStatus / type→approvalType 后端早已支持)。同时**补录 OpenAPI 既有漂移**:该端点原 yaml 漏写 `approvalNo`/`approvalType`/`actionType`/`approvalStatus`(DTO/mapper 一直支持)且重复列了 PageNo/PageSize,本次补齐为真实入参集合。链路:`ApprovalCommandQueryRequest`→`ApprovalCommandQuery`→`ConsoleOpsQueryService.approvals`→`ApprovalCommandMapper.xml`(select+count 同步)。纯加法、向后兼容。新增 `ApprovalCommandQueryIntegrationTest` 的 requesterId / keyword 跨列用例。**注**:`/queries/audits` 经核后端 service+mapper+OpenAPI **已完整支持**前端全部筛选维度(operationType/result/operatorId/fileId/traceId/时间范围),无需后端改动,前端可直接迁;`/queries/alerts` 存在前后端契约错位(前端发 `acknowledged`/`startDate`/`endDate`,后端 DTO 实为 `status`/无时间参,且 traceId 后端精确、前端子串),需单独契约对齐,本批不动。详见 `docs/backlog/client-side-aggregation-pagination.md`。 |
| 2026-06-20 | **实例/工作流可逆暂停恢复(ADR-044 Phase B-2)**:新增 `POST /api/console/instances/{id}/{pause,resume}` 与 `POST /api/console/workflow-runs/{id}/{pause,resume}`(ROLE_ADMIN + `@AuditAction` + 类级 `@Idempotent`)。可逆暂停:job_instance 暂停停发新分区、workflow_run 暂停停推下游 DAG 节点,在途自然终结,resume 回 RUNNING;区别于破坏性 cancel/terminate。经既有 `ConsoleOrchestratorProxyService` 通用 action 转发到 orchestrator `/internal/{instances,workflow-runs}/{id}/{pause,resume}`(proxy 无改动,action 即路径段)。openapi 新增 4 path,复用 `CommonResponseString`。 |
| 2026-06-17 | **SDK 运行时可见性 2 件(纯后端,FE 门户页待独立 batch-console 前端仓接入)**:① **worker 协议兼容告警**:`WorkerFingerprintResponse`(`GET /api/console/workers/fingerprints`)新增只读 `compatibility` 对象 `{status: OK\|SDK_OUTDATED\|PROTOCOL_UNSUPPORTED\|UNKNOWN, reasonCode, reportedSdkVersion, platformSdkMajor}`,由后端 `WorkerCompatibilityEvaluator` 按 worker 上报的 `sdkVersion` 对照平台当前支持 SDK 主版本算出(`worker_registry` 只存 sdkVersion、无 per-worker 协议 schemaVersion,故纯 sdkVersion-major 判定;解析不出 → UNKNOWN,不做无依据判断)。向后兼容新增字段,不动 worker 注册/心跳写路径。② **SDK catalog 后端端点**:新增只读 `GET /api/console/sdk/catalog`,返回开发者门户数据源 `{protocolVersion(supportedMajors/current/rejectedFrom,源 SUPPORTED_MAJOR_VERSIONS), languages(lang/artifact/latestVersion/installSnippet/conformanceStatus,版本取自各 SDK package.json/pyproject/Cargo.toml/pom——未发布标 repo-version), sharedConstants(镜像 sdk-shared-constants.yaml), docs}`。新增 `SdkPlatformConstants` 镜像 + `SdkPlatformConstantsParityTest` 对照 `docs/api/sdk-shared-constants.yaml` 防漂移;`ConsoleSdkCatalogServiceTest` 对照真实包元数据。openapi 新增 `WorkerCompatibility`/`SdkCatalog` schema。 |
| 2026-06-16 | **配置引导 3 项(让新人看得懂怎么填)**:① **字段说明示例填实**:`ConfigPackageExcelWorkbookWriter` 把最难字段(`query_param_schema`/`config_json`/import 与 export 两套 `field_mappings`/`default_query_sql`/`step_params`)的示例从空 `{}` 换成提取自 e2e fixture 的真实非空结构(import 用 `jdbcMappedImport` schema/table/columnMappings/conflictColumns/systemBindings、source/targetColumn/type/required/format;export 用 sourceColumn/header/format、命名参数 SELECT)。② **补设计承诺 sheet/列**:配置模板新增 `五类Worker示例` sheet(IMPORT/EXPORT/PROCESS/DISPATCH/ATOMIC 各一份整行范例，ATOMIC 明确无 Pipeline)+ `依赖说明` sheet(job→template/channel/queue 引用 + DB fallback 规则)+ 字段说明新增「填写示例」列(完整可抄片段);均只读不参与解析。③ **readiness 报怎么补**:`GET /api/console/tenants/{tenantId}/readiness` 的 `ReadinessItem` 加 `hint`(怎么填:在哪个 sheet 填哪个字段)+ `docRef`(指向 `docs/runbook/first-tenant-config-quickstart.md` / 字段说明),向后兼容新增字段。openapi 新增 `ReadinessItem`/`TenantReadinessResult` 文档参考型 schema 描述 `data` 形态;readiness 200 响应**仍保留 `CommonResponseObject` 包装**(`data` type=object 不收窄),以免改 wrapper 触发 oasdiff `response-property-type-changed` 破坏性变更,只在 `hint`/`docRef` 上做加法式扩展。 |
| 2026-06-16 | **租户/用户初始化 3 项优化**:① **首登强制改密 + 默认密码部署告警**:`console_user_account` 加 `must_change_password`(V174;内置账号 admin/auditor/config-admin 置 true)。登录响应新增 `mustChangePassword` 标记;新增 `POST /api/console/auth/change-password`(本人改密,清标志+踢会话);管理员 `reset-password` 置 must_change=true;改密守护过滤器拦截 must_change 账号的写操作(白名单除外)直到改密;`ConsoleDefaultPasswordGuard` 启动检测内置账号是否仍是出厂 `admin123`——prod fail-fast / 非 prod WARN。② **租户就绪自检**:新增只读 `GET /api/console/tenants/{tenantId}/readiness`,扫 template/channel/queue/job 配置闭环返回 `{ready, blocking[], warnings[]}`(enabled 模板关键字段空、渠道凭据缺、queue_code 悬空=blocking);ADR-026 dry-run 边界内(看配置完整性 √,不看业务结果 ✗)。③ **一键 provision**:`POST /api/console/tenants` 加可选 `initConfigFrom`/`initMode`(默认不复制=向后兼容),建租户→复制默认配置→就绪自检一次闭环,响应从 tenant 改为 `{tenant, configInit?, readiness}`(superset)。`ConsoleAuthTokenResponse` schema 加 `mustChangePassword`。 |
| 2026-06-15 | **通知端点权限收紧 + 通知投递接通(P1 审计修复)**:`/api/console/notifications/channels` 与 `/rules` 的 create/update/delete/test 端点权限从 `ROLE_ADMIN\|ROLE_TENANT_ADMIN\|ROLE_TENANT_USER` 收紧为 **`ROLE_ADMIN\|ROLE_TENANT_ADMIN`**(只读角色 `ROLE_TENANT_USER` 不应改通知配置);读端点(list/get)不变保留普通用户。无 path/schema 增删。配套修复:① `updateRule` 补 channel 存在性校验(原只 create 校验,update 可写入失效 channelCode 致规则永不命中);② 通用通知中心(`notification_channel`/`subscription_rule`)此前有 CRUD+前端但投递链只读旧 `webhook_subscription`、配的规则永不生效——新增 `SubscriptionRuleWebhookDispatcher` 让 `channel_type=WEBHOOK` 的规则经 `selectEnabledByEventType` join `notification_channel` 真正参与投递(复用 WebhookDispatcher 投递/HMAC/重试),非 WEBHOOK 类型显式 log 跳过不静默,与旧 webhook_subscription 两路并存。**注**:`notification_channel.config_json` 的 webhook key(url/secret)契约从未正式定义(旧 webhook 用 `callbackUrl`),实际 key 名需对前端。 |
| 2026-06-14 | **新增 biz 分片目录 shard-catalog(P2 tenant-routing 拓扑登记)**:3 端点 `GET/PUT /api/console/ops/shard-catalog` + `DELETE /api/console/ops/shard-catalog/{placementKey}`。平台 ROLE_ADMIN 登记「有哪些片 + 各片位置(host/port/db)+ 状态」,作为前端「分片列表」视图 + placement 指派 key 白名单的权威源(取代依赖 worker 配置 routing.shards)。写 `batch.business_shard_catalog`(V171,platform 库),**只存位置不存账密**(secretRef 仅凭据引用名,凭据走 secrets)。生效边界:本表是「登记/可见/校验」层,worker 实际连接池仍由其 routing.shards 配置 + secrets 在启动时构建,改本表不动运行中 worker 的池(需重启重建)。upsert/delete 带 `@AuditAction`。placement 指派校验改为优先查 catalog(enabled 片)→ 回退 routing.shards 配置。新增单测 `ConsoleBusinessShardCatalogController/ServiceTest`。 |
| 2026-06-14 | **新增 biz 租户分片 placement 管理(P2 tenant-routing)**:3 端点 `GET/PUT /api/console/ops/tenant-placements` + `DELETE /api/console/ops/tenant-placements/{tenantId}`。平台 ROLE_ADMIN 跨租维护「哪个租户在哪片」:list 全量映射、upsert 指派/迁片、delete 取消(回退 hash)。写 `batch.business_tenant_placement`(V170,platform 库),**只存 tenant→placement key,不涉账密**(凭据走 secrets/biz-shards)。`placementKey` 受 `^[a-z0-9-]+$` 约束防 typo;worker 侧 `DbTablePlacementResolver` 按 TTL 缓存读,迁片最迟一个 TTL 生效。复用 batch-common `BusinessTenantPlacementEntity`;mapper 全局视图无 tenant 过滤(本表即全局映射,非 `<if tenantId>` 守护)。runbook `docs/runbook/biz-tenant-routing.md`。新增单测 `ConsoleBusinessTenantPlacementControllerTest` / `ConsoleBusinessTenantPlacementServiceTest`。 |
| 2026-06-08 | **补齐本地文件系统后端上传闭环**：`POST /api/console/files/presign-upload` 从“存储直传签名”收敛为兼容命名的“应用托管上传会话”，返回 `fileId/uploadUrl/uploadMethod/contentField/storageBucket/storagePath`；新增 `PUT /api/console/files/{fileId}/content?tenantId=` multipart `file` 写入 `BatchObjectStore`，S3 与 filesystem 共用同一逻辑对象路径，不暴露真实磁盘路径；`POST /api/console/files/{fileId}/confirm-arrival` 在 orchestrator 内部先校验对象存在并回写实际 `file_size_bytes`，避免只确认 DB、不确认文件内容。 |
| 2026-06-07 | **⚠️ Breaking — dry-run L3 探测 backend-neutral 正名**(`POST /api/console/dry-run`):无 path / schema 增删,但 `params` 探测 key 与返回 finding code 改名。① 入参 key `minioBucket` → **`s3Bucket`**(OpenAPI `DryRunRequest.params` 描述同步);② finding code `EXEC_MINIO_BUCKET_INVALID` / `EXEC_MINIO_CLIENT_UNAVAILABLE` / `EXEC_MINIO_BUCKET_OK` / `EXEC_MINIO_BUCKET_MISSING` / `EXEC_MINIO_PROBE_FAILED` → **`EXEC_S3_BUCKET_INVALID` / `EXEC_S3_CLIENT_UNAVAILABLE` / `EXEC_S3_BUCKET_OK` / `EXEC_S3_BUCKET_MISSING` / `EXEC_S3_PROBE_FAILED`**;③ summary key `l3MinioProbed` → **`l3S3Probed`**。动机:对象存储客户端已迁移 AWS SDK v2(#401)、配置面已 `objectStorage.*`(#402),探测契约同步做 backend-neutral(MinIO / AWS S3 / OSS / COS 通用)。**调用方影响**:旧调用方传 `minioBucket` 将不再触发 bucket 探测(静默回退到默认 bucket),按 finding code 分支的 FE 需同步改 `EXEC_S3_*`。**服务端 MinIO 实现不变**(镜像 / compose 服务名保持),仅命名层正名。 |
| 2026-06-06 | **新增 `GET /api/console/files/fs-download?b&k&e&s`**(对象存储抽象 Phase 2 阶段二):FilesystemObjectStore 后端专用的令牌验证下载端点。S3 后端走存储原生 presign 直发,FS 后端无此能力 → 应用签 HMAC-SHA256 令牌(`<bucket>|<key>|<exp>`,`Base64URL` sig)+ 经此端点代下。**匿名访问 — HMAC 令牌即授权**(常时间 `MessageDigest.isEqual` 比较 + exp 检查),`ConsoleSecurityConfiguration` 加入匿名白名单。`@ConditionalOnProperty(name="batch.storage.backend", havingValue="filesystem")` —— S3 模式不装载,完全无回归。Controller 通过 `BatchObjectStore.get` 取流(加密装饰层透明生效),`StreamingResponseBody` 流式返回。失败:bad/expired token → 401;object not found → 404;key 含 `..` → 400(`FilesystemObjectStore` traversal 校验)。**范围边界**:仅 FS 模式生效,与 S3 presign 互补不冲突;现有 `presign-download`(S3 真签名)端点未变。新增单测 `FilesystemPresignDownloadControllerTest`(有效令牌/篡改/过期/traversal 四 case) |
| 2026-06-04 | **workflow-dag-designer Polish — 版本历史闭环升级(PR #370 降级 → V167 历史表真实接入)**:把 PR #370 的"降级返当前 1 条 / detail 仅支持 current"路径替换为真实多版本:V167 新建 `batch.workflow_definition_version`(`id` BIGSERIAL / `tenant_id` / `workflow_definition_id` / `workflow_code` / `version` / `workflow_name` / `workflow_type` / `enabled` / `nodes_json` JSONB / `edges_json` JSONB / `saved_by` / `saved_at` / `summary`,UNIQUE `(tenant_id, workflow_definition_id, version)` + idx `(workflow_definition_id, version DESC)`,archive 镜像 + ArchiveSchemaDriftCheck.ARCHIVED_TABLES 登记)。`DefaultConsoleWorkflowDefinitionApplicationService.fullUpdate` 在 `updateAndBumpVersion` 成功后同事务追加快照(`ObjectMapper.writeValueAsString` 序列化 entity list),`saved_by` 取 SecurityContext.username,`summary` 暂留 null(FE 未提交字段)。`listVersions` 走 `WorkflowDefinitionVersionMapper.listByDefinitionId`(version desc + 最新 current),历史表无数据时降级单条 current(兼容 PR #370);`getVersion` 当前 version 走主表,历史 version 走 `findByDefinitionIdAndVersion` + JSONB 反序列化,不存在 → NOT_FOUND。Controller `RBAC` 同步扩展到 `ROLE_ADMIN | ROLE_AUDITOR | ROLE_TENANT_ADMIN | ROLE_TENANT_USER`(read-only)。i18n 新增 `error.workflow.version.not_found` + `error.workflow.version_snapshot.{serialize,deserialize}_failed`(en + zh_CN 1:1)。FE PR #60 版本 diff 页从「当前 vs 空」降级恢复为真实多版本 diff。**范围边界**:不做物理回滚(设计 §2 明确)、不做版本 cleanup / TTL(后续 ArchivePolicy 走)、不暴露 summary 编辑入口(FE follow-up)、不动 FE。新增单测 `DefaultConsoleWorkflowDefinitionApplicationServiceVersionTest`(5 case:fullUpdate 后历史表 1 行 / 多次 fullUpdate N 行 / list 全量返回 current flag / list 降级单条 / detail JSONB 反序列化)|
| 2026-06-04 | **workflow-dag-designer Polish 版本下拉(BE 部分,batch-console PR #60 真实接入)**:新增 2 端点 — ① `GET /api/console/workflow-definitions/{id}/versions?tenantId=` 列出版本(返 `[{version, savedBy, savedAt, summary, current}]`);② `GET /api/console/workflow-definitions/{id}/versions/{version}?tenantId=` 取指定版本完整 definition(复用 `WorkflowDefinitionDetailResponse`)。RBAC:`ROLE_ADMIN | ROLE_TENANT_ADMIN`;租户作用域走 `ConsoleTenantGuard.resolveTenant`。**降级实现**:平台尚无 `workflow_definition_version` 历史归档表(`db/migration/` 全扫确认无),list 仅返回单条"当前版本"摘要,`savedAt = workflow_definition.updated_at`、`savedBy / summary = null`、`current = true`;detail 仅支持 `version == current`,其他版本号一律 NOT_FOUND + i18n `error.workflow_version.not_found`。FE 此前 fallback 「to=current vs from=空」,本 PR 提供真实端点后 FE 可直接消费;follow-up 引入历史归档表后接口语义不变,只是返回更长 list。**范围边界**:不做物理回滚(设计 §2 明确不做)、不做版本 diff 算法(在 FE 做)、不强行加 migration。i18n key `error.workflow_version.not_found` en + zh_CN 1:1。新增单测 `ConsoleWorkflowVersionsControllerTest`(4:成功列出当前版本 / 降级仍返 1 条 / 跨租户 404 / 单版本 detail OK + stale 404) |
| 2026-06-04 | **workflow-dag-designer MVP BE 回退 DAG 校验(`PUT /api/console/workflow-definitions/{id}/full`)**:无 path 增删、无 request/response schema 改。新增 `WorkflowDagValidator`(`batch-console-api/.../domain/workflow/validation/`),在 `DefaultConsoleWorkflowDefinitionApplicationService.fullUpdate` 锁校验后、持久化前同步跑;违反任意一条 → `BizException.of(VALIDATION_ERROR, "error.workflow.dag.<reason>", args...)` → 400。规则:节点数 ≤ 200、nodeCode 唯一、恰好 1 START、≥ 1 END、边端点必须已知、Kahn 无环、从 START BFS 可达、JOB.related_job_code 非空、FILE_STEP.related_pipeline_code 非空 + 必须命中同租户 `pipeline_definition`(新增单一 mapper method `PipelineDefinitionMapper.countByJobCode(tenantId, jobCode)`)、GATEWAY 出度 ≥ 2、GATEWAY.nodeParams 非空(承载 gateway_strategy)。i18n key `error.workflow.dag.*` 13 条(en + zh_CN 1:1)。FE client-side validators 仍按 lane 走,BE 是数据真相源防绕过 / 防恶意输入。**范围边界**:仅拓扑 + 引用完整性,不裁定业务对错(ADR-021)、不做 N+1 性能优化(MVP 节点 ≤ 200)、不做高级图分析。新增单测 `WorkflowDagValidatorTest`(18 case 覆盖每条规则 + 成功路径 + MAX_NODES 边界);`ConsoleWorkflowFullUpdateControllerTest` 加 2 case(DAG 含环 / FILE_STEP pipelineCode 不存在)|
| 2026-06-04 | **workflow-dag-designer BE Spike(docs/design/workflow-dag-designer.md)**:新增 4 端点 — ① `PUT /api/console/workflow-definitions/{id}/full` 画布全量替换(body `{definition, expectedVersion?, lockToken?}`,definition 复用 `WorkflowDefinitionSaveRequest`,同事务删旧 node/edge + 重写 + `version += 1`,workflowCode 不可改;失败:CONFLICT 锁不归属/锁未持有/expectedVersion 冲突、INVALID_ARGUMENT code 试改、NOT_FOUND);② `PUT /{id}/lock` 申请编辑锁(Redis SETNX,key `wf-design-lock:{tenantId}:{definitionId}`,5min TTL,value JSON `{lockedBy, expiresAt}`;别人持锁 → 409 含 lockedBy);③ `DELETE /{id}/lock` 释放锁(必须持锁人,204;锁过期幂等 no-op;非持锁人 403);④ `PUT /{id}/lock/renew` 续期 5min(持锁人;锁过期 → 409 让前端重 acquire)。新增 BE-only 内部 service `WorkflowDesignLockService`(独立于 ShedLock,后者是 scheduled job 互斥不复用)。同步新增下拉数据源(BE-only 缺失补)`GET /api/console/queries/job-definitions/codes?tenantId=` + `GET /api/console/queries/pipeline-definitions/codes?tenantId=`,只返回 enabled=true 的 (code, name) 二元组,按 code 升序,不分页(假定 < 数百)。RBAC:full / lock 三端点要求 `ROLE_ADMIN | ROLE_TENANT_ADMIN`;codes 沿用 queries controller 类级 `ROLE_*`。租户作用域全部走 `ConsoleTenantGuard.resolveTenant`。i18n key `error.workflow_design_lock.*`(held_by_other / required / not_owner / expired / serialize_failed)+ `error.workflow_full_update.*`(code_immutable / version_conflict)en + zh_CN。**范围边界**:仅服务端持久化 + 锁机制 + 下拉补齐;DAG 拓扑校验语义(画布 / FE)/ 版本对比 diff(后续 Polish)/ 协同编辑均不做。新增单测 `WorkflowDesignLockServiceTest`(6)+ `ConsoleWorkflowFullUpdateControllerTest`(3) |
| 2026-06-04 | **修复 BFF 双重 `CommonResponse` 包装(J1 Bug 2 / ADR-026 e2e integration-adr-features:18)**:`POST /api/console/ops/dry-run/plan` + `GET /api/console/result-versions/{effective,id}` + `POST /api/console/result-versions/{id}/{promote,reject}` + `POST /api/console/ops/batch-day-replay/sessions` + `POST /sessions/{id}/{approve,cancel}` + `GET /sessions/{id}` 共 **9 处**(ConsoleResultVersionController list / ConsoleBatchDayReplayController entries 早就单独 unwrap 过,本次扫齐遗漏的 7 处 + dry-run 1 处)controller 把 orchestrator 返回的整个 `CommonResponse<T>` envelope 当作 data 整体写入 `responseFactory.success(resp)`,导致 FE 收到 `{success:true, data:{success:true, data:{...真实负载...}}}` 嵌套,e2e 断言 `data.findings` 落到 `data.data.findings` 而误判 success=false。本次抽 `ConsoleResponseFactory.forwardOrchestrator(Map)` helper:解 envelope 的 `data` 透传;若 envelope `success=false` 则抛 `SYSTEM_ERROR + error.console.orchestrator_forward_failed`(防御层回退)。**无 path 增删、无 request 字段改**;响应外形从"双层 envelope"恢复为协议契约规定的"单层 envelope"。新增单测 `planShouldUnwrapOrchestratorEnvelopeAndNotDoubleNest` + `planShouldPropagateOrchestratorFailureEnvelope` 守护回归 |
| 2026-06-03 | **新增 `GET /api/console/queries/pipeline-progress?tenantId&workerCodes=`**(2026-06-03 落地 docs/design/pipeline-stage-progress-display.md):批量查指定 worker 当前 pipeline stage 行级进度,返回 `[{workerCode, rowsProcessed, totalRowsHint, heartbeatAt}]` 列表,**仅 IMPORT LOAD 流式 stage 在跑时有值**(EXPORT GENERATE 当前不回报生成中的行数，后续评估见[Worker 整改方案](../plans/worker-design-remediation-plan-2026-11-22.md#export-生成中进度)。PROCESS/DISPATCH 的原子 stage 不定义行数)。配套:SDK wire `HeartbeatRequest` + 平台 `WorkerHeartbeatDto` 末尾追加 `Long rowsProcessed` + `Long totalRowsHint`(2 字段,NON_NULL 序列化,LOAD/GENERATE 之外 stage / 空闲态都是 null);Python SDK `_heartbeat.py` 同步对齐;新增 `PipelineStageProgressSink`(worker 进程级 AtomicReference,LoadStep 每 chunk flush 后 publish,stage 结束/异常 clear);新增 `PipelineStageProgressCache`(orchestrator in-mem ConcurrentHashMap,5min TTL,**不持久化**——进度只关心当前,过期由读侧 lazy 清理);新增内部端点 `GET /internal/pipeline-progress?tenantId&workerCodes=`(orchestrator → console-api,走 `DownstreamFallback.callOrFallback` 失败降级空 list)。FE 已先合 batch-console#55,本 PR 之前 FE 是 fallback 「—」展示,合后真实数据接入 |
| 2026-06-08 | **修正公开 `GET /api/console/queries/pipeline-progress` 契约为 `?pipelineInstanceId=`**：前端 FilePipelineObservability 按 pipeline instance 拉取 step 进度，返回 `{pipelineInstanceId, steps:[{stepId,pipelineInstanceId,stepCode,stageCode,rowsProcessed,totalRowsHint,lastHeartbeatAt}]}`。console-api 从 `batch.pipeline_step_run` 左连接 `batch.pipeline_progress`，用 pipeline instance 反查 tenant 后走 `ConsoleTenantGuard` 校验。旧 `tenantId&workerCodes` 入口只保留为兼容/内部降级路径，不再作为 OpenAPI 公开契约。 |
| 2026-06-08 | **新增 `GET /api/console/stream/pipeline-progress/events`**：发布低频命名 SSE 事件 `pipeline-progress-dirty`，payload 只含 `tenantId/pipelineInstanceId/jobInstanceId/reason/version/updatedAt`，不含 `rowsProcessed` 明细。前端收到 dirty 后防抖调用 `GET /api/console/queries/pipeline-progress?pipelineInstanceId=` 拉快照；后台发布器按 `pipelineInstanceId` 节流，默认 5s 扫描、10s 同 pipeline 节流。 |
| 2026-06-03 | **P1+P2 BE 安全加固**(历史审计见 docs/archive/audit/deep-scan-be-security-2026-06-03.md):无 path 增删,无 request 字段改;仅响应侧 `GET /api/console/api-keys` / `GET /api-keys/{id}` 不再回写 `keyHash`(此前实际无 FE 消费),新增字段 `salt` / `keyHashAlgo` 均标 `@JsonIgnore` 不外露。配套:① `ApiKeyHasher`(PBKDF2-HMAC-SHA256 600k iter + per-key 16B salt)替代裸 SHA-256,新签发一律 `pbkdf2`,老行登录命中后异步升级(V166 migration:加 `salt VARCHAR(64)` + `key_hash_algo VARCHAR(16) DEFAULT 'sha256'`,`key_hash` widen 256);② `ConsoleAuthenticationFilter` 撤掉"bypass-mode 时 JWT 失败降级到 admin"分支,客户端带 token 必按 token 严判;③ `ConsoleSecurityProperties.@PostConstruct` 启动期拒 CORS origins 含 `*` / `null` / 空白条目,ArchTest `CorsWildcardArchTest` 静态防回退;④ `RlsTenantSessionSupport` 改 `set_config(?,?,true)` PreparedStatement + `[A-Za-z0-9_\-]{1,64}` 形态白名单;⑤ `HttpTaskExecutor` 响应头落 `task_result.output` 前按固定黑名单(Set-Cookie / Authorization / Cookie / Proxy-Authorization)脱敏为 `[REDACTED]` |
| 2026-06-02 | **新增 `POST /api/console/ops/atomic-task-configs` + `GET ?taskType=`**(Round-1 TOP-8 / R3-5,BE scaffold,FE follow-up):承接 B.2 atomic 节点"可保存配置"诉求,原 console 只展示 `ConsoleAtomicTaskTypeSchemaService` 静态 schema 不存,本次落 V165 新表 `batch.atomic_task_config`(`id` BIGSERIAL / `tenant_id` NOT NULL / `task_type` / `name` / `parameters` JSONB / `created_by` / `created_at`/`updated_at`,UNIQUE `(tenant_id, task_type, name)`,archive 镜像 + ArchiveSchemaDriftCheck 登记)。POST 创建链:租户解析 → `ConsoleAtomicTaskTypeSchemaService` 校验 `taskType` 命中四类内置 + `parameters` key 落 schema + 必填非空 → `SensitiveDataValidator`(#242)拒 password/secret/apiKey 等关键字 → `ObjectMapper` 序列化为 JSONB `::jsonb` 入库,`@Transactional` 在 service。GET 按 `(tenant_id, task_type)` 列,`created_at` 倒序。Controller 返 `CommonResponse<T>`,租户作用域走 `ConsoleTenantGuard.resolveTenant`。新增 console 侧 `AtomicTaskConfigEntity` / `AtomicTaskConfigCreateParam` / `AtomicTaskConfigMapper`(+XML)/ `ConsoleAtomicTaskConfigService` / `ConsoleAtomicTaskConfigController`;i18n `error.atomic_task_config.*` 8 条 + zh_CN。FE 工作流编辑器接入留 follow-up |
| 2026-06-02 | **Round-3 #8(Round-2 §4 P0 #8):新增 `GET /api/console/ops/atomic-runtime-status`** + atomic worker 暴露 Actuator 端点 `/actuator/atomicruntime`。承接 #252-K1 隐式 prod 默认显式化:`HttpExecutorProdDefaults.applyProdDefaults` 加 `INFO` 启动日志(`ADR-029 prod hardening: enforce-allowlist auto-enabled (was=...)`,显式 / prod-default / 已开三态都打);atomic worker 新增 `AtomicRuntimeStatusService` + `AtomicRuntimeStatusEndpoint` 把 4 个 executor 当前 effective 安全门控(`shell.{enabled,commandWhitelistSize}` / `sql.{enabled,dialect}` / `http.{enabled,enforceAllowlist,enforceAllowlistSource,allowlistHostsSize}` / `storedProc.{enabled,allowedSchemasSize}`)做成只读快照;Console 加 `ConsoleAtomicWorkerClientProperties` + `AtomicWorkerInternalRestClient`(走 `DownstreamFallback` callOrFallback,5s/10s 超时)反向拉取。Operator 角色(TENANT_ADMIN+)+ 菜单 `/ops/atomic-runtime`。返回 `available=false` 时 FE 显示降级 banner |
| 2026-06-02 | **新增 `GET /api/console/workers/fingerprints` + `/summary`**(SDK Phase 5 / SDK-P5-3,console Lane D):租户视图查看 worker 运行指纹(V163 给 `batch.worker_registry` 加的 `build_id` / `sdk_version` 列,SDK Phase 5 register 已上报)。list 返 `ONLINE` + `DRAINING` worker(`heartbeat_at` 倒序,上限 200),含 `workerCode` / `buildId` / `processId` / `sdkVersion` / `status` / `heartbeatAt`;summary 按 `(buildId, sdkVersion)` 聚合 ONLINE 数,count desc,空值 SQL 层 COALESCE 为字面量 `(unknown)`。供运维灰度切 buildId 时排查与可视化用,取代 SQL 直查。只读、走 console-api 读写分离只读路径,worker_registry 由 orchestrator 写入;租户管理员看本租户、平台管理员可跨租户(`ConsoleTenantGuard.resolveTenant`)。新增 `WorkerFingerprintRow` / `WorkerFingerprintSummaryRow` / `WorkerFingerprintMapper`(+XML)/ `WorkerFingerprintResponse` / `WorkerFingerprintSummaryResponse` / `ConsoleWorkerFingerprintController`。FE 看板页留 follow-up(见 docs/archive/2026-06-02-* TOP #5) |
| 2026-06-01 | **新增 `GET /api/console/atomic-task-types/schema` + `GET /api/console/tasks/{taskId}/heartbeat-details`**(FE 2-B / 2-C 读端点前置):前者返回平台内置原子四类(sql/shell/stored_proc/http)的参数 schema + 安全闸**静态目录**(console-api 不依赖 batch-worker-atomic,以静态镜像维护,字段与各 `*TaskExecutor.PARAM_*` + `*ExecutorProperties` 对齐),非租户维度、对所有租户一致,供工作流编辑器渲染内置节点表单。后者按租户读 `batch.job_task`(V161)最新心跳进度:`heartbeat_details` JSONB `::text` 读出后解析为 JSON 透传,无心跳时 details=null,未命中(或跨租户)404;租户作用域在 mapper WHERE 强制。两者均只读,走读写分离只读路径。新增 console 侧 `AtomicTaskTypeSchema` / `ConsoleAtomicTaskTypeSchemaService` / `ConsoleAtomicTaskTypeController`;`JobTaskHeartbeatEntity` / `JobTaskMapper`(+XML)/ `TaskHeartbeatDetailsResponse` / `ConsoleTaskHeartbeatService` / `ConsoleTaskController` |
| 2026-06-01 | **新增 `GET /api/console/custom-task-types` + `/count` + `/{taskTypeCode}`**(SDK Phase 3 M3.1 / API-P3-1):租户查看 SDK 声明的自定义 taskType(`custom_task_type_registry`,由 worker register 上报 descriptor 维护)。list/count 仅 ACTIVE,按 `last_declared_at` 倒序;detail 返回单条含 `descriptor` JSONB 全文(`::text` 读出原样透传),未命中 404。只读、走读写分离只读路径,租户管理员看本租户、平台管理员可跨租户(`ConsoleTenantGuard.resolveTenant`)。新增 console 侧 `CustomTaskTypeEntity` / `CustomTaskTypeMapper`(+XML)/ `ConsoleCustomTaskTypeController` |
| 2026-05-31 | **补 `GET /api/console/my-workers` + `GET /api/console/my-workers/count` 到 OpenAPI**(ADR-035 P4 BE):#172 落地 `ConsoleMyWorkerController` 时漏更 yaml,`check-console-openapi-paths.py` 在 main 报红 → full-ci-gate 失败。本次补 OpenAPI 定义恢复绿。两端点都按 `is_self_hosted=true` 过滤,租户管理员看自己 SDK 自托管 worker 列表 + 计数。FE 列表页 P4 后续 |
| 2026-05-30 | **任务级 log viewer 后端 `GET /api/console/queries/job-execution-logs`**(P0):在已有 `batch.job_execution_log` 表(V7)上加只读查询,锚定单个 `jobInstanceId`(必填),支持 `logLevel`(DEBUG/INFO/WARN/ERROR)/ `logType`(SYSTEM/BUSINESS/RETRY/ALARM/AUDIT)/ `jobPartitionId` / `keyword`(message 模糊)过滤 + 双轨分页(ADR-031 cursor,order by id desc)。补运维痛点:之前 console 无法在线看某实例执行日志,只能 SSH 翻文件。注意已有 `GET /queries/execution-logs` 是 `file_audit_log` 别名,与本端点不同表。新增 console 侧 `JobExecutionLogEntity` / `JobExecutionLogQuery` / `JobExecutionLogMapper`(+XML)/ `JobExecutionLogQueryRequest` / `ConsoleJobExecutionLogResponse`,查询走 `ConsoleJobQueryService.jobExecutionLogs`。新增 schema `CommonResponseJobExecutionLogList` |
| 2026-05-19 | **`GET /api/console/system/cron-preview` Cron 工具接口**:校验 + 计算下 N 次执行时刻,用 Quartz `CronExpression`(与 trigger 调度器同一份代码,时间与真实触发完全一致)。返回 `{expr, valid, error?, nextRuns[], timezone}`,nextRuns ISO-8601 UTC 升序,count 默认 3 上限 20,时区取 `batch.timezone.default-zone`。供前端 `CronExprInput` 防抖调用,替换之前 FE 自实现的不准解析。`batch-console-api` 新加 `org.quartz-scheduler:quartz` 直接依赖(不引 starter-quartz,免拉 Job/Trigger/Scheduler 整套 DI) |
| 2026-05-19 | **`DELETE /api/console/admin/test-data?prefix=...`(admin-only 批量级联清理测试数据)**:解决 e2e 跑完业务表 60-85% 是 `e2e-*` 残留的问题。按 FK 反向 DELETE 11 张表(job_partition / job_instance / workflow_node / workflow_edge / workflow_definition / job_definition / file_channel_config / file_template_config / console_user_account / archive_policy / tenant),`@Transactional` 全表事务,任何一段失败整体回滚。prefix 强制 `^[a-zA-Z][a-zA-Z0-9_-]{2,32}$` 正则 + SQL `LIKE 'prefix-%'`,空 prefix / SQL 通配符直接 400,只匹配 `prefix-xxx` 不会误删 `prefixer` 这种合法资源。`@AuditAction` 留痕到 console_operation_audit。FE `e2e/global-teardown.cjs` 自动调用 |
| 2026-05-19 | **通用用户操作审计 `GET /api/console/queries/operation-audits` + `@AuditAction` 切面落地**:新建 `batch.console_operation_audit` 表(V130,17 列含 aggregateType/aggregateId/action/operatorId/operatorRole/result/params(JSONB)/traceId/requestId/ipHash/uaHash/eventVersion),由 `AuditAspect` 在 `@AuditAction` 标注的方法成功返回后**同事务**写入(业务回滚 → audit 也回滚,强一致)。schema 字段顺序与将来 Kafka topic 对齐,迁移时只换 sink。试点端点:alert ack/silence/close、approval approve/reject/batchApprove/batchReject、instance cancel/terminate/partition retry/cancel、auth login/logout、apiKey create/revoke、alertRouting create/update/toggle、outbox cleanup/republish(共 16 处)。敏感操作(login、apiKey.create)显式 `recordParams=false` 避免密码/明文 key 落表。新增 `ConsoleOperationAuditResponse` + `CommonResponseConsoleOperationAuditList` schema |
| 2026-05-19 | **维护模式 / 降级开关落地**:新增 `batch.console.maintenance.{enabled,message,eta-at,read-only}` 配置 + `MaintenanceModeFilter`(放在 SecurityFilterChain 最前,白名单 `/actuator/**` / `/api/console/auth/check` / `/api/console/auth/logout` / `/api/console/system/maintenance`)+ `GET /api/console/system/maintenance` 状态探活(始终 200,permitAll)。enabled=true:除白名单外整站返 503 + JSON `{maintenance, readOnly, message, etaAt}` + `Retry-After` header;readOnly=true:仅写方法(POST/PUT/PATCH/DELETE)503,GET 通过并打 `X-Maintenance: read-only` header。前端轮询 30s 自动切换 banner / 降级页 / 写按钮禁用。SOP 见 `docs/runbook/maintenance-mode.md` |
| 2026-05-19 | **`GET /api/console/queries/instances` 新增 `slaBreached` 过滤**:供移动端 OpsSummary 「SLA 违约」入口跳转 MJobInstances 走服务端筛选,避免客户端只过滤当前页造成「分页与计数不一致」。判定逻辑与 `countSlaBreaches` 一致:`deadline_at < now AND instance_status IN (CREATED/WAITING/READY/RUNNING/PARTIAL_FAILED)`。`JobInstanceQuery` record 加 `Boolean slaBreached`,JobInstanceMapper.xml selectByQuery + countByQuery 同步加 SQL 片段 |
| 2026-05-19 | **Job Bundle 严格 all-or-nothing 落地**：`TenantConfigBatchInitRequest` 新增 `strict` 布尔(默认 false 保留 ConfigSync 部分成功语义);`DefaultConsoleTenantConfigInitApplicationService.initForTenant` 检测 strict=true 且 totalFailed>0 时抛 `StrictBundleAbortedException`,由外层 `@Transactional` 触发整体回滚;`DefaultConsoleJobBundleApplicationService.create/importBundle` 强制 strict=true。OpenAPI `/jobs/bundle/create` `/jobs/bundle/import` description 改为 "Strict all-or-nothing",与实现对齐。新增单测 `batchInit_strictModeRollsBackOnItemFailure` |
| 2026-05-19 | **补漏端点 `GET /api/console/meta/pipeline-stages` + `GET /api/console/meta/step-impls`**：后端 `ConsoleMetaController` 已实现、前端 `api/meta.ts` 已调用，但 OpenAPI 漏写导致 `check-console-openapi-paths.py` 报红。pipeline-stages 返回 `Map<pipelineType, List<stageCode>>`（与 `ConfigPackageExcelValidator.STAGES_BY_TYPE` 同源）；step-impls 入参可选 `module=IMPORT\|EXPORT\|PROCESS\|DISPATCH` 过滤 `step_registry` 已注册 impl_code。同次修复 `ImportFailureE2eIT.scenarioC` 因 `IMPORT_LOAD_CONFIG_INVALID` 列入 `NON_RETRYABLE_ERROR_CODES` 后短路死信导致 retry_count=0 的断言漂移 |
| 2026-05-18 | **Job Bundle 接口落地**：新增 `POST /api/console/jobs/bundle/create`、`GET /api/console/jobs/bundle/export`、`POST /api/console/jobs/bundle/import`。Bundle 复用 `ConfigSyncBundlePayload`，覆盖 jobDefinitions/workflowDefinitions/pipelineDefinitions/fileChannels/fileTemplates/resourceQueues/batchWindows/businessCalendars/quotaPolicies/alertRoutings；create 固定写当前租户，import 支持 targetTenantIds，写接口均走 `Idempotency-Key` 与后端事务。同次补齐既有 `GET /api/console/auth/public-key` OpenAPI 漏项，消除路径漂移。 |
| 2026-05-16 | **补 `GET /api/console/workflow-definitions/{id}/mermaid` 到 OpenAPI**:Mermaid viewer feature commit `8ea52c39` 加了端点但漏更 yaml,门禁脚本 `check-console-openapi-paths.py` 报红。Schema `WorkflowMermaidResponse{mermaid}` + 通用包装 `CommonResponseWorkflowMermaidResponse`。前端 `../batch-console/src/api/workflow.ts:140` 已调用,本次只补契约文件 |
| 2026-05-13 | **补 createUser 端点 `POST /api/console/users`**（ROLE_ADMIN，幂等）：V34 注释一直声称"通过该端点创建账号"但端点未实装；只需要 controller + service.create + yaml 定义即可（Mapper.insert 早已存在）。Request `{tenantId?, username, password, displayName?, authoritiesCsv?}`（username 规则同 CreateTenantRequest，password 最少 8 位），username 跨租户唯一时拒绝重名；authoritiesCsv 空时落 USER 默认。`createArrivalGroup` **不补**——`FileArrivalGroup` 不是表，是 `file_record.metadata_json` 聚合视图（按 fileGroupCode GROUP BY），没有"创建"语义，到达组由文件上报自然形成 |
| 2026-05-13 | **MCatchUp 审批按钮复活准备**：`ConsolePendingCatchUpResponse` 加 `approvalNo` + `approvalStatus`（来自 `batch.approval_command` LEFT JOIN，关联键 `target_id=request_id AND approval_type='CATCH_UP'`）。`PendingCatchUpMapper.selectByQuery` SQL 加 JOIN，未走统一审批的旧记录 approvalNo=null。前端 MCatchUp 拿到 approvalNo 后走统一审批 `POST /api/console/approvals/{approvalNo}/approve\|reject` |
| 2026-05-13 | **/queries/instances + /queries/workflow-runs 暴露 traceId 过滤**：OpenAPI 显式声明 `$ref TraceIdFilter`，配合既有 BE Mapper 过滤能力，前端不再走"拉全量 + 客户端 filter"回退；同步把 `WorkflowRunMapper.trace_id = #{traceId}` 改为 `like concat('%', ..., '%')`，与 `JobInstanceMapper` 模糊匹配语义对齐 |
| 2026-05-11 | **工作流编辑器画布高亮**：`POST /api/console/workflow-definitions/{id}/validate` 响应升级为 `DagValidationResult { valid, errors: string[], findings: DagValidationFinding[] }`。新增 `DagValidationFinding{code, level: ERROR\|WARNING, message, nodeCode?, edgeId?}`，前端拿到 finding 可按 nodeCode/edgeId 在画布上高亮对应单元（之前只返字符串数组）。`errors` 保留作向后兼容（next minor 删除），新代码请消费 findings。15 条规则按 code 枚举：MISSING_START / MULTIPLE_START / MISSING_END / MULTIPLE_END / EDGE_SOURCE_MISSING / EDGE_TARGET_MISSING / JOB_REF_MISSING / JOB_REF_NOT_FOUND / JOB_REF_DISABLED / EDGE_CONDITION_MISSING_EXPR / CYCLE_DETECTED / UNREACHABLE_FROM_START / CANNOT_REACH_END |
| 2026-05-10 | 新增 `GET /api/console/auth/check`：轻量鉴权探针，登录 → 204，未登录 → 401（走 SecurityConfig entryPoint）。专给 nginx `auth_request` / 反代鉴权用（如 `/docs/*` VitePress 静态站点接入控制台登录态时高频探测），不查 DB / 不组菜单，避免拖累现有 `GET /me`（要做 menu filter）。`@PreAuthorize("isAuthenticated()")` 显式声明，与 controller 其他端点一致 |
| 2026-05-10 | **API 对齐审计**：补录 `GET /api/console/ops/cluster-diagnostic/terminal-children`（集群诊断 — 终止节点子节点健康检查，`ROLE_ADMIN`，入参 `tenantId`，响应 `CommonResponseObject`），此端点已在控制器中实现但 OpenAPI 漏写 |
| 2026-05-07 | **ADR-017 Stage 6 result_version console 接入 + ADR-020 BATCH_DAY_REPLAY 审批接入**：（A）新增 5 个 `/api/console/result-versions/*` 端点 — `GET ?businessKey&limit`（按 businessKey 列举所有版本，含 PENDING / EFFECTIVE / SUPERSEDED / ARCHIVED / DRY_RUN）/ `GET /effective?businessKey`（当前 EFFECTIVE，同 businessKey 至多 1 条）/ `GET /{id}`（含完整 payload_json）/ `POST /{id}/promote`（PENDING → EFFECTIVE）/ `POST /{id}/reject`（PENDING → ARCHIVED）。orchestrator 端 `ResultVersionController` 提供 `/internal/orchestrator/result-versions/*` 同形 5 端点；写路径走 `ResultVersionPromoteService`，由 partial unique index `uk_result_version_effective` 保 EFFECTIVE 单版唯一。（B）**ADR-020 审批接入收尾**：`DefaultConsoleApprovalApplicationService.approve` switch 加 case `BATCH_DAY_REPLAY` — 接受 payload `{sessionId, tenantId}`，approve 后转发到 orchestrator `batch-day-replay/sessions/{id}/approve` 推进 PENDING_APPROVAL → RUNNING；approver 取自 operatorId（审批人），payload 字段缺失抛 `error.batch_day_replay.invalid_argument` |
| 2026-05-07 | **ADR-018/020/026 前端待办接口对齐**：（1）**ADR-020 批次日重放** 新增 5 个 `/api/console/ops/batch-day-replay/sessions...` 端点 — `POST sessions`（提交，scope ∈ ALL/ALL_FAILED/SUBSET_JOB_CODES/OUTPUTS_ONLY，autoApprove 控制 RUNNING 直起还是 PENDING_APPROVAL）/ `POST sessions/{id}/approve` / `POST sessions/{id}/cancel` / `GET sessions/{id}` / `GET sessions/{id}/entries`（按 status 过滤进度）；新增 schema `BatchDayReplaySubmitRequest`。orchestrator 端 `BatchDayReplayController` 由 `BatchDayReplayService` 后端落地，已含 OUTPUTS_ONLY 同步 promote。（2）**ADR-026 dry-run** 新增 `POST /api/console/ops/dry-run/plan` — L1 CONFIG_VALIDATE / L2 SCHEDULE_PLAN / L3 EXECUTION_PLAN 三档；新增 schema `DryRunPlanRequest`；L3 探测 SQL EXPLAIN / MinIO bucketExists / HTTP HEAD reachability，**不写 instance / 不调外部投递**（红线 priority-scope §5）；`ConsoleJobInstanceResponse` 加 `dryRun` + `failureClass` 字段。（3）**ADR-018 跨日 DAG** `ConsoleWorkflowNodeResponse` 加 `crossDayDependencies` JSON + `crossDayDependencyTimeoutSeconds` 让 UI 渲染依赖图。新增公共 schema `CommonResponseObjectArray` |
| 2026-05-07 | **ADR-022 v0.1** 新增 `POST /api/console/forensic/export` + `GET /api/console/forensic/export/{exportId}/download`：v0.1 同步生成 bundle（zip 含 manifest.json + job-instances.json + batch-day-operation-audits.json），SHA-256 attestation，落本地 fs。仅 ROLE_ADMIN。Schema `ForensicExportRequest` 含 `tenantId / bizDateFrom / bizDateTo / jobCodes? / exportFormat? / requestedBy?`。orchestrator 端 `POST /internal/forensic/export` 由 `ConsoleOrchestratorProxyService.requestForensicExport` 转发；service 同步打包 + sha256 + insert PROCESSING / markCompleted / markFailed 三态机。**v0.2 才做**：*_history 影子表 / OSS 对象锁 / 7 年保留 / 异步生成 / 配置 point-in-time 重建。**主链路无影响** —— 仅运维 ops pull，不在 trigger / claim / report 路径 |
| 2026-05-06 | 新增 `POST /api/console/batch-days/operate`：批量日治理 5 个动作 `FREEZE / RELEASE / SKIP / REOPEN / CLOSE` 统一入口（dispatcher 风格 body 路由，避免 5 条独立路径）。`BatchDayOperateRequest` schema：`tenantId / calendarCode / bizDate / action / operatorId / reason`，action 走 `^(FREEZE\|RELEASE\|SKIP\|REOPEN\|CLOSE)$` 校验。Console 控制器 `ROLE_ADMIN` + `@Idempotent`；orchestrator 端 `POST /internal/batch-days/operate` 由 `ConsoleOrchestratorProxyService.batchDayOperate(...)` 转发，状态机由 `BatchDayOperationService` 推进、同事务双写 `job_execution_log` + V105 `batch_day_operation_audit`；RELEASE 触发 `batch_day_waiting_launch` 下一日重放 |
| 2026-05-06 | `RerunRequest` 显式补跑策略入参（§5.5）：`resultPolicy`（`CREATE_NEW_VERSION` / `KEEP_BOTH` / `MANUAL_CONFIRM_EFFECTIVE`，默认 `CREATE_NEW_VERSION`）、`configVersionPolicy`（`USE_ORIGINAL_CONFIG` / `USE_LATEST_CONFIG` / `USE_SPECIFIED_VERSION`，默认 `USE_ORIGINAL_CONFIG`）、`configVersion`（仅 `USE_SPECIFIED_VERSION` 必填）。后端 `@Pattern / @Positive` + 跨字段校验；策略经 `CompensationPayload` → `CompensationSubmitCommand` → `LaunchRequest.params` 透传到 `job_instance.rerun_policy_snapshot`。同步补齐 OpenAPI `RerunRequest` schema（之前缺 `targetId / batchNo / relatedFileId / operatorId / approvalId / strategy` 字段）。`targetInstanceNo` 不再 required（与 `targetId` 二选一即可，BATCH 路径 dedupKey 可全空）|
| 2026-05-03 | `GET /api/console/meta/enums` 新增字典 key：`deadLetterErrorClass`（V90）/`quotaExceededStrategy`（V89）；同步 `CommonResponseMetaEnums` |
| 2026-05-03 | `POST /api/console/config/tenant-init` 与 `POST /api/console/config/tenant-copy` 的 requestBody 改为 `$ref` 引用：新增 `TenantConfigBatchInitRequest`（含 11 个嵌套 Spec：`JobDefinitionSpec` / `WorkflowDefinitionSpec`(`NodeSpec`/`EdgeSpec`) / `PipelineDefinitionSpec`(`StepSpec`) / `FileChannelSpec` / `FileTemplateSpec` / `ResourceQueueSpec` / `BatchWindowSpec` / `BusinessCalendarSpec` / `TenantQuotaPolicySpec` / `AlertRoutingSpec`）+ `TenantConfigCopyRequest` + `TenantConfigCopyType` enum。**修复**：原 yaml 中两处 requestBody 是 `type: object` 占位 / inline 手写，前端 codegen 拿不到完整结构；现改 `$ref` 后能完整生成 11 个 Spec 类型。`TenantConfigCopyType` 后端 `@JsonCreator` 兼容 `JOB`/`WORKFLOW`/`PIPELINE` 简写已在 schema description 注明 |
| 2026-04-30 | **i18n 三元组持久化(V77/V78)** + **ADR-009 节点 outputs(V72)**:`POST /internal/tasks/{taskId}/report` 请求体 `TaskExecutionReportDto` 追加 `errorKey: string` + `errorArgs: string`(JSON 数组,跨进程透传 BizException.of 的 i18n key + args);追加 `outputs: Map<String, Object>`(SUCCESS 时 worker 上报节点产出,如 fileId/recordCount/receiptCode 等,orchestrator 序列化写 `workflow_node_run.output` JSONB 列,供下游 workflow 节点 `$.nodes.<X>.output.<key>` DSL 引用)。`@JsonIgnoreProperties(ignoreUnknown=true)` 保护滚动升级期未识别字段。console 读路径(11 个 query service)过 `LocalizedErrorRenderer` 按当前 Locale 重渲染历史失败记录文案 |
| 2026-04-30 | **ADR-010 trigger 异步路径**:新增内部 Kafka topic `batch.trigger.launch.v1`(版本化,key=`tenantId:requestId`,value=`LaunchEnvelope` JSON,headers `X-Trace-Id`/`X-Tenant-Id`/`X-Envelope-Version`)。trigger → orchestrator 调度链走 outbox+Kafka 异步模式（2026-05-02 固化，`HttpOrchestratorTriggerAdapter` 同步 HTTP 桥已删除） |
| 2026-04-27 | P0-1.5 ExecutionMode 运行时打通（紧接 P0-1 模型层）。`TaskDispatchMessage` v1 schema 末尾追加 `highWaterMarkIn` 字段（FULL/CDC 为 null;旧 worker 反序列化忽略未知字段，前向兼容）；`POST /internal/tasks/{taskId}/report` 请求体 `TaskExecutionReportDto` 追加 `highWaterMarkOut` 字段（worker 业务逻辑通过 `ExecutionContext.attributes(PipelineRuntimeKeys.HIGH_WATER_MARK_OUT)` 写入，框架自动透传）。orchestrator 在 `DefaultLaunchService.buildJobInstanceEntity` 给 INCREMENTAL job 从上次成功实例的 `high_water_mark_out` 读出作 IN；`DefaultTaskOutcomeService` 成功路径回写 OUT 到 `job_instance.high_water_mark_out`，失败/重试不推水位 |
| 2026-04-27 | P0-1 ExecutionMode 一等公民化（`docs/design/batch-classification-and-gaps.md` §4.1）。`ConsoleJobDefinitionResponse` 新增 `executionMode`（FULL / INCREMENTAL / CDC，required，默认 FULL）和 `watermarkField`（增量水位字段名，可空）；`POST /api/console/job-definitions` 与 `PUT /api/console/job-definitions/{id}` 请求体接受同名字段（请求 schema 仍 `type: object`，前端按字段名传即可）；`/api/console/meta/enums` 新增字典 `executionMode`（3 项）。后端 V73 migration 给 `job_definition` 加 `execution_mode/watermark_field`，给 `job_instance` 加 `high_water_mark_in/out`；运行时打通（worker 读写水位）后续 commit |
| 2026-04-26 | 补录 `ConsoleConfigCacheController` 6 条路径到 OpenAPI（commit a9b38d17 在 2026-04-25 引入但 yaml 漏写，CI path 一致性校验失败）：`POST /api/console/ops/cache/evict-{job-definition,all-job-definitions,workflow-definition,business-calendar,batch-window,quota-policies}`，全部为 `ROLE_ADMIN` Ops 救急入口（DB 直改后手动 evict orchestrator Redis cache，避免等 5min TTL 自然过期）；正常 console 写路径已自动 afterCommit evict |
| 2026-04-23 | 新增 `GET /api/console/queries/partitions`：按作业实例分页查询 `job_partition` 列表，支持 `partitionStatus` 过滤，按 `partition_no ASC` 排序；响应 `ConsoleJobPartitionResponse`（13 字段：`id/tenantId/jobInstanceId/partitionNo/partitionKey/partitionStatus/workerGroup/workerCode/retryCount/businessKey/leaseExpireAt/startedAt/finishedAt`）。前端 PartitionView 改为服务端分页，替换已废弃的本地聚合调用 |
| 2026-04-20 | 触发器运维 5 条路径由 `/api/console/triggers` 迁到 `/api/console/ops/triggers`（list/{jobCode}/register/unregister/pause/resume），语义归 Ops 救急入口；日常禁用 job 请走 `toggleEnabled`，`TriggerReconciler` 以 30s 周期把 Quartz 收敛到 DB（`ROLE_ADMIN` 权限不变，限流路径前缀同步调整） |
| 2026-04-20 | `/api/console/meta/enums` 的 `triggerType` 字典新增 `RERUN`（重跑触发）；与 V62 迁移中扩展的 `ck_trigger_request_type` / `ck_job_instance_trigger_type` CHECK 约束对齐；OpenAPI `MetaEnumItem` 由后端反射下发，schema 无需改 |
| 2026-04-20 | 删除 7 个单表 Excel 维护接口的 upload/preview/previewWorkbook/apply（job-definitions / workflows / business-calendars / quota-policies / batch-windows / file-channels / pipeline-definitions，共 28 条路由，均已由 tenant-package 合并导入取代）。保留各自 `/export` 和 `/template` 导出；同步删除 49 个仅被这些端点引用的 schema（含 Common/Preview/Apply wrapper 和 per-entity request body） |
| 2026-04-20 | 补录 `POST /api/console/auth/stream/ticket` 到 OpenAPI（2026-04-18 新增端点，Changelog 已记但 yaml 漏写，CI path 一致性校验失败）；新增 `ConsoleSseTicketResponse` schema（`{ticket: string}`）和 `CommonResponseConsoleSseTicketResponse` 包装器 |
| 2026-04-18 | `GET /api/console/auth/me` 响应体 `ConsoleAuthProfileResponse` 补齐 `menus` 字段（后端早已下发，OpenAPI 漏写导致前端 codegen 不可见，退化为硬编码）；新增 `ConsoleMenuGroup` / `ConsoleMenuItem` schema，字段：`key`/`title`/`icon`/`minRole`（VIEWER/OPERATOR/ADMIN）、`children`、`path`；前端应从 `menus` 渲染侧边栏，废弃本地硬编码 navigation |
| 2026-04-18 | 新增 `POST /api/console/auth/stream/ticket` SSE 一次性 ticket 鉴权端点；SSE 连接支持 `?ticket=` 参数（替代已移除的 `?token=`）；outbox-deliveries/outbox-retries stream 补充业务事件发布；`/meta/enums` 新增 8 个字典：triggerStatus/deliveryStatus/notificationChannelType/tenantStatus/logType/workflowDefinitionStatus/tenantConfigInitAction/triggerResourceType；OpenAPI 补 9 个 enum schema |
| 2026-04-17 | 抽取 `DictEnum` 接口（`code()` / `label()`），batch-common 下全部 60 个公共枚举统一实现；`ConsoleMetaQueryService.EnumReg` 精简为 `(key, enumClass)` 两字段，`GET /api/console/meta/enums` 新增 3 个字典 key：`fileDispatchStatus` / `fileReceiptStatus` / `pipelineRunStatus`（原为裸枚举，补齐 code/label 后对外暴露）；守护测试 EXCLUDED 白名单从 6 收窄到 3（保留 `ResultCode` / `WorkflowNodeCode` / `JobStatus`），新增 DictEnum 实现的强制断言 |
| 2026-04-17 | `GET /api/console/meta/enums` 新增 17 个字典 key：`priorityLevel` / `aiPromptDecision` / `checksumType` / `workflowJoinMode` / `fileDispatchRunStatus` / `compensationStatus` / `retryScheduleStatus` / `encryptType` / `compressType` / `errorSinkType` / `priorityBand` / `stepInstanceStatus` / `runMode` / `skipAction` / `workflowNodeRunStatus` / `deadLetterReplayStatus` / `skipThresholdMode`；同步补齐 `CommonResponseMetaEnums` schema 定义；新增 `ConsoleMetaEnumRegistrationTest` 守护测试，强制新增枚举二选一：注册或加入显式 EXCLUDED 白名单 |
| 2026-04-16 | 6 个 Excel 控制器（file-templates/file-channels/alert-routings/batch-windows/quota-policies/resource-queues）的 upload/apply 请求响应统一为共享类型 `ExcelUploadResponse`/`ExcelApplyResponse`/`ExcelApplyRequest`/`ExcelRowIssue`，旧 per-entity schema 改为 `$ref` 别名 |
| 2026-04-16 | `ExcelApplyResponse` 新增 `skippedRows` 字段；`ExcelPreviewResponse`（6 个 per-entity 变体）新增 `previewWorkbookUrl` 字段 |
| 2026-04-16 | 新增 `POST /api/console/config/alert-routings/excel/quick-import`：一键导入（upload + validate + apply 合并），无错误自动 apply（`applied=true`），有错误返回 preview + workbook URL（`applied=false`）；支持 `skipInvalid` 参数跳过无效行 |
| 2026-04-11 | list 查询 `enabled` 参数默认值改为 `true`：job-definitions / workflow-definitions / file-channels / file-templates 四类列表接口（含 `/queries/` 前缀版本），不传 `enabled` 时只返回已启用记录，需查禁用记录需显式传 `enabled=false` |
| 2026-04-11 | 软删除改 `PATCH`：`POST /{id}/toggle?enabled=` 及 `POST /batch-toggle` 统一改为 `PATCH /{id}`（body: `EnabledPatchRequest`）和 `PATCH /batch`（body: `BatchEnabledPatchRequest`），适用于 job-definitions / workflow-definitions / file-channels / file-templates |
| 2026-04-11 | `POST /api/console/files/delete` 改为 `DELETE /api/console/files/{fileId}`，请求体拆为 path/query 参数，统一物理删除走 `DELETE` 方法 |
| 2026-04-11 | 移除 `DELETE job-definitions/{id}`、`workflow-definitions/{id}`、`file-channels/{id}`、`file-templates/{id}`；软删除统一走 `PATCH /{id}`，`DELETE` 仅保留于物理删除场景 |
| 2026-04-11 | 删除 `DELETE /api/console/users/{id}`：账号不可物理删除，停用走 disable，彻底下线走租户 suspend |
| 2026-04-11 | 删除 `POST /api/console/users`（独立创建账号）：每个租户仅一个运营账号，由建租户接口统一创建，后续通过 `PUT /api/console/users/{id}` 调整权限 |
| 2026-04-12 | 新增 `GET /api/console/config/tenant-package/excel/export`：导出当前租户全量配置包为 8-Sheet xlsx（job_definition / file_channel / alert_routing / pipeline / pipeline_step / workflow_definition / workflow_node / workflow_edge），文件可直接回灌至合包导入接口 |
| 2026-04-12 | 10 个独立 Excel 导入 Controller 的 upload / preview / previewWorkbook / apply 端点标注 `deprecated`；export / template 端点不受影响；推荐改用 `/api/console/config/tenant-package/excel` 系列接口 |
| 2026-04-12 | `GET /api/console/meta/enums` 新增三个 key：`operationType`（文件审计操作类型，10 个值）、`operationResult`（SUCCESS / FAILED）、`fileStatus`（文件状态，11 个值）|
| 2026-04-12 | 新增 `GET /api/console/meta/biz-types?tenantId=`：按租户动态返回 `file_record` 中已有的 distinct `biz_type` 值，用于文件列表业务类型下拉筛选 |
| 2026-04-12 | 新增 `GET /api/console/config/tenant-package/excel/template`、`POST /upload`、`GET /preview/{token}`、`GET /preview/{token}/workbook`、`POST /apply/{token}`：8-Sheet 租户配置包 Excel 导入（job_definition / file_channel / alert_routing / pipeline / workflow，单事务，含跨 Sheet 依赖校验） |
| 2026-04-12 | `POST /api/console/tenants/batch`：`initConfigFrom` 不传时默认使用 `default` 模板租户（原逻辑：不传则跳过配置初始化） |
| 2026-04-12 | `POST /api/console/tenants/batch` 新增可选字段 `initConfigFrom`（源租户 ID）和 `initMode`（默认 `SKIP_EXISTING`）：非空时建完租户后自动复制源租户全部配置，响应体从 `List<ConsoleTenantResponse>` 改为 `{tenants, configInit}`（`configInit` 在未传 `initConfigFrom` 时为 null） |
| 2026-04-12 | 补齐 OpenAPI 缺失接口 `GET /api/console/config/file-templates/excel/preview/{uploadToken}/workbook`；修正 18 处 CRUD 创建/更新/复制响应体错误类型（`CommonResponseLong`/`CommonResponseString` → `CommonResponseObject`）；协议正文同步 PATCH 改造、移除已删除的 user create/delete 和 POST files/delete 接口描述 |
| 2026-04-11 | 新增 `POST /api/console/tenants/batch` 批量建租户端点，共享密码（≥12位）+ 用户名前缀（默认 `op-`），单事务 |
| 2026-04-11 | `POST /api/console/tenants` 新增必填字段 `username`/`password`，建租户时同步创建 `ROLE_TENANT_USER` 操作账号 |
| 2026-04-12 | `GET /api/console/meta/enums` 新增 6 个字典 key：`taskStatus` / `partitionStatus` / `workflowRunStatus` / `approvalType` / `outboxPublishStatus` / `aiPromptCategory`；OpenAPI 响应 schema 由 `CommonResponseObject` 改为精确的 `CommonResponseMetaEnums`，补全所有 34 个 key 的 schema 定义 |
| 2026-04-11 | 补齐 5 个新域（BatchWindow/BusinessCalendar/PipelineDefinition/TenantQuotaPolicy/ResourceQueue）Excel Upload/Preview/Apply 全套 schema（共 47 个），消除所有悬空 $ref；添加 Changelog 标识 |

## Common Headers

- `X-Request-Id`: optional, generated by server if absent
- `X-Trace-Id`: optional, generated by server if absent
- `X-Tenant-Id`: optional, can be used by gateway or upstream
- `X-Operator-Id`: ignored by the server. The operator is always taken from the authenticated principal; a client- or gateway-supplied value is not trusted.
- `Idempotency-Key`: required for operations with an enforced idempotency contract
- `Cookie: batch_console_token=<jwt>`: Console session credential issued as an HttpOnly cookie
- `X-XSRF-TOKEN`: for protected writes, send the `XSRF-TOKEN` cookie and copy its value into this header
- Security headers are emitted by the backend on every console response:
  - `Content-Security-Policy`
  - `X-Frame-Options`
  - `X-Content-Type-Options`
  - `Referrer-Policy`
  - `Permissions-Policy`
  - `Strict-Transport-Security`

## Common Response Body

```json
{
  "code": "SUCCESS",
  "message": "success",
  "data": {},
  "meta": {
    "requestId": "req-20260321T100000Z-ab12cd34",
    "traceId": "1a2b3c4d5e6f7890",
    "timestamp": "2026-03-21T10:00:00Z"
  }
}
```

## Standard Data Models

### CommonResponse<T>

- `code`: application-level status code
- `message`: human-readable status message
- `data`: typed payload, list, or documented primitive
- `meta`: request tracing metadata

### PageRequest

- `pageNo`: 1-based page number
- `pageSize`: number of items per page
- New paginated endpoints should use `PageRequest` instead of ad hoc limit fields when practical.

### PageResponse<T>

- `total`: total number of items
- `pageNo`: current page number
- `pageSize`: requested page size
- `items`: page items

### Common Header Mapping

- `X-Request-Id` and `X-Trace-Id` are propagated into response metadata.
- `X-Tenant-Id` is the tenant context input used by gateway or upstream.
- Write actions and audit trails record the authenticated principal as the operator. `X-Operator-Id` is not read; requests that send it are handled as if it were absent.
- For operations that enforce idempotency, send `Idempotency-Key` and keep it stable when retrying the same submission.
- A protected write includes the session cookie and the matching CSRF cookie/header pair.

## API Contract Rules

### Authentication And Authorization

- Console endpoints are protected by Spring Security.
- `POST /api/console/auth/login` validates a Console account and issues the session JWT in `Set-Cookie` as `batch_console_token` with the HttpOnly attribute. OIDC login issues the same session cookie.
- Single-account login is single-session by default. A fresh login invalidates older JWTs for the same username and tenant.
- `POST /api/console/auth/token` renews the cookie for an authenticated session. Both login and renewal return session metadata in the JSON body.
- `POST /api/console/auth/logout` clears the session cookie and revokes the current token when present.
- To prepare for writes, retain the `XSRF-TOKEN` cookie from a Console GET such as `/api/console/auth/me`. Send that cookie and its value in `X-XSRF-TOKEN` with protected writes. Login, logout and token renewal are exempt from the CSRF check.
- `GET /api/console/auth/me` returns the current authenticated principal and the role-filtered `menus` tree from `ConsoleMenuRegistry`. The console uses its paths as a visibility limit and supplies localized titles and ordering locally. Backend titles are Chinese; this endpoint does not select a language. Endpoint authorization remains authoritative.
- `ROLE_ADMIN` can perform all write actions.
- `ROLE_AUDITOR` is read-only for operational views and queries.
- `ROLE_TENANT_ADMIN` can access config and worker operations, but not all write actions.
- `ROLE_TENANT_USER` can view job/file/workflow status, trigger jobs, and download exports, but cannot modify configurations or perform ops actions.
- AI endpoints require both role access and prompt authorization checks.

### Role Permission Matrix

| Operation | ADMIN | AUDITOR | TENANT_ADMIN | TENANT_USER |
|-----------|:-----:|:-------:|:------------:|:-----------:|
| Dashboard / Query / Meta / Realtime SSE | ✅ | ✅ | ✅ | ✅ |
| Job/File/Workflow status view | ✅ | ✅ | ✅ | ✅ |
| Scheduler snapshot view | ✅ | ✅ | ✅ | ✅ |
| Report Excel export | ✅ | ✅ | ✅ | ✅ |
| File pipeline observability | ✅ | ✅ | ✅ | ✅ |
| Job definition / workflow definition detail view | ✅ | ✅ | ✅ | ✅ |
| **Trigger job** | ✅ | ❌ | ❌ | ✅ |
| Config view (template / channel / Excel export) | ✅ | ✅ | ✅ | ❌ |
| Config modify (create / update / Excel import) | ✅ | ❌ | ✅ | ❌ |
| Config delete / reset | ✅ | ❌ | ❌ | ❌ |
| Ops actions (compensate / rerun / approve / dead-letter) | ✅ | ❌ | ❌ | ❌ |
| Notification channel / rule CRUD | ✅ | ❌ | ✅ | ❌ |
| Notification delivery log view | ✅ | ✅ | ✅ | ✅ |
| Config approval (submit / approve / reject) | ✅ | ❌ | ❌ | ❌ |
| Config approval detail view | ✅ | ✅ | ✅ | ❌ |
| Config sync (export / preview / import) | ✅ | ❌ | ❌ | ❌ |
| Config sync log view | ✅ | ❌ | ❌ | ❌ |
| Worker management (drain / restore) | ✅ | ❌ | ✅ | ❌ |
| Scheduler actions (pause-all / resume-all) | ✅ | ❌ | ❌ | ❌ |
| Alert management | ✅ | ❌ | ✅ | ❌ |
| **Tenant management (CRUD)** | ✅ | ❌ | ❌ | ❌ |
| **Tenant list / detail view** | ✅ | ❌ | ✅ | ❌ |
| **User account management (CRUD)** | ✅ | ❌ | ✅ (own tenant and grantable roles only) | ❌ |

### Tenant Rules

- Login (`POST /api/console/auth/login`) does not require `tenantId`; the backend resolves tenant from the globally unique username.
- All other requests must carry an explicit `tenantId` either in the request body, query string, or upstream header mapping.
- Server-side tenant resolution is authoritative.
- Tenant mismatch must fail fast with `FORBIDDEN` or `STATE_CONFLICT` depending on the route semantics.
- Frontend must not treat tenant values as trusted client state.

### Idempotency Rules

- Write APIs annotated with `@Idempotent` require `Idempotency-Key`. `ConsoleIdempotencyCoverageContractTest` checks coverage and records exceptions such as authentication. Sending the header on an exempt write opts in to deduplication.
- The key must be stable for the same business action and unique across distinct actions.
- 前端为每次 `POST /api/console/auth/stream/ticket` 换票生成新幂等键，同一次 HTTP 传输重试沿用原键。该端点允许无键调用，下一次连接仍应单独申请新票。
- Workflow启动/重放的原请求重试仍保持原键并核对原回执；不能将票据发行的新键规则套到业务重试上。
- Duplicate write requests must be safe to retry.
- If idempotency handling is missing on an `@Idempotent` endpoint, the request fails with HTTP `400` and `MISSING_IDEMPOTENCY_KEY`.
- **Two-tier storage & HTTP status contract (ARCH-20261113-01)**:
  - `ConsoleIdempotencyInterceptor` binds `tenant + method + uri + Idempotency-Key`. `preHandle` reserves a Redis `PENDING` lease (`30s`, `600s` for `/api/console/ai/chat/stream`, renewed every `10s` via CAS). On 2xx completion, `afterCompletion` upgrades Redis to `DONE` (24h TTL) and persists a durable completion digest in PostgreSQL (`ConsoleDurableIdempotencyStore`). On non-2xx failure, `PENDING` is deleted so the caller can safely retry with the same key.
  - `409 CONFLICT` with `"idempotentReplay": true`: the same key already completed 2xx (from Redis `DONE` or PostgreSQL durable completion). Callers must **not** mint a new key; read target resource state instead.
  - `409 CONFLICT` with `Retry-After: 30` (or `600` for SSE) and without `idempotentReplay`: the original request is still in flight (`PENDING`).
  - `503 SERVICE_UNAVAILABLE`: Redis or durable completion store is unreachable (fail-closed); safe to retry later with the same `Idempotency-Key`.
- **Unknown-outcome recovery boundary**:
  - When a write request times out or loses connection, callers should first verify outcome via read-only lookup endpoints where available (`GET /api/console/config/batch-operation` for `TENANT_COPY`/`JOB_BUNDLE_CREATE`/`JOB_BUNDLE_IMPORT`, `GET /api/console/config/sync/requests/status` for config sync, internal `GET /api/triggers/launch/status` for trigger launch), or retry with the **same** `Idempotency-Key` to observe `409 idempotentReplay:true` vs `409 PENDING`.
  - Residual crash window: if the Console JVM crashes after a downstream/DB mutation commits but before `afterCompletion` writes `DONE` / durable completion, the Redis `PENDING` lease expires after `30s`. Before minting a new `Idempotency-Key` after an ambiguous crash/timeout on non-idempotent actions, operators/clients must check domain read-only state (e.g. job instance / workflow run / approval / audit list).

### Request And Response Rules

- Use `GET` for read-only endpoints.
- Use `POST` for commands, approvals, operations, and state transitions.
- Response bodies should use the common envelope:
  - `code`
  - `message`
  - `data`
  - `meta`
- `data` must be a typed DTO, list, or a documented primitive. Avoid anonymous `Map<String, Object>` in new endpoints.
- Approval lists, config release lists, secret version lists, change logs, and batch approval results use dedicated response DTOs instead of raw entities or generic maps.
- `meta` carries request tracing information and server timestamp.
- Treat all response strings as plain text. The frontend must not inject untrusted content through `innerHTML` or equivalent HTML sinks.
- New endpoints should prefer explicit DTOs over raw entities and should reuse `PageRequest` / `PageResponse` when pagination is required.
- Approval status values currently exposed by the backend are `PENDING`, `APPROVED`, `REJECTED`, and `EXECUTED`; the frontend should not assume `CLOSED` or `CANCELLED` are terminal approval states.

### Query And Pagination Rules

- Query endpoints should be filterable by `tenantId` and domain-specific identifiers.
- For list endpoints, prefer bounded result sets and explicit limit defaults.
- New list APIs should define pagination or at least `limit` semantics in both protocol and OpenAPI.
- Sorting and filtering should be explicit in request DTOs; do not rely on implicit database ordering.

### Error Semantics

- Validation failures use `VALIDATION_ERROR` or `INVALID_ARGUMENT`.
- Missing authentication maps to `UNAUTHORIZED`.
- Access violations map to `FORBIDDEN`.
- Missing resources map to `NOT_FOUND`.
- Concurrent or state mismatch cases map to `CONFLICT` or `STATE_CONFLICT`.
- Unimplemented or temporarily unavailable capabilities must not silently return success.

### Compatibility Rules

- Backward-compatible changes:
  - adding nullable fields
  - adding new endpoints
  - adding new enum values when documented
- Breaking changes:
  - removing fields
  - renaming fields
  - changing field semantics
  - changing idempotency or tenant behavior
- Breaking changes must update this document, `console-api.openapi.yaml`, and the frontend contract together.
- Prefer additive evolution over mutation of existing payloads.

### Text Safety Rules

- High-risk user-visible text fields are normalized before persistence or forwarding. These fields include reasons, titles, descriptions, prompts, and audit previews.
- Rich text is not a supported input format for the console API.
- Query and audit responses may contain escaped text. The frontend should render them as text nodes and not assume HTML markup.
- If a field needs to carry structured data, it must be encoded as JSON and validated as JSON, not as free-form HTML.

### Excel Config Maintenance Rules

- Excel maintenance is a controlled extension of the console, not a general-purpose file upload feature.
- All Excel-backed config flows must follow `upload -> preview -> apply -> export` through a dedicated adapter layer.
- Upload requests must use `multipart/form-data` with a single form field named `file`.
- `upload` returns an `uploadToken` and the token is the only handle used by `preview` and `apply`.
- `preview` must be a read-only check; it may validate and summarize rows, but it must not persist anything.
- `apply` must take the `uploadToken` in the path and the idempotency key header in the request headers.
- `export` remains a raw `.xlsx` download, not a JSON response.
- Each importable object also provides `GET /template` for downloading a blank template (for first-time import with no existing data).
- `file template config`, `file channel config`, `workflow definition / node / edge`, `job definition`, and `alert routing / notification policy` are the first-class editable domains.
- Excel templates must be user-facing edit forms, not raw database dumps.
- The main sheet should use frozen headers, required-field highlighting, enum dropdowns where practical, sample values, and automatic column sizing.
- A workbook should include a concise instruction sheet and, where useful, a dictionary sheet for enum values and a validation sheet for preview errors.
- Preview must report row numbers, column names, and validation reasons so the user can correct the sheet without guessing.
- `workflow definition / node / edge` and the safe subset of `job definition` are exportable and optionally importable only under strict validation.
- `config release`, `config change log`, `secret version`, `audit log`, `scheduler snapshot/history`, `worker registry`, and `outbox retry/delivery` are export-only records.
- Secret material, tokens, passwords, approval records, and other runtime facts must never be accepted as Excel import sources.
- Import payloads must be validated against a whitelist of editable columns before any write is applied.
- Excel processing logic must stay inside a dedicated adapter layer; controllers must only handle HTTP boundaries.

### Frontend Security Rules

- Use text binding for all server-provided strings.
- Do not render API strings via `innerHTML`, `v-html`, `dangerouslySetInnerHTML`, or similar APIs unless the content has been explicitly sanitized and approved.
- Do not trust role claims for security decisions on the client. They are only for routing and menu visibility.
- Treat `401` as login/session failure and `403` as an authorization or CSRF failure. Do not infer authorization by inspecting response body text.

## URL Design Conventions

### HTTP Method Assignment

| Method | Semantics | Typical usage |
|--------|-----------|---------------|
| `GET` | Read, never mutates state | Query, detail, list, export |
| `POST` | Create a resource **or** trigger a command/action | Create, trigger, approve, cancel |
| `PUT` | Idempotent full replacement of an existing resource | Update resource definition (replaces the whole record) |
| `DELETE` | Remove a resource | Hard delete |

`PATCH` 用于显式设置资源的目标状态。请求体包含 `enabled` 目标值，重复设置相同目标值不得变成反转操作。

- 现有 Job/Workflow/File Channel/File Template 沿用 `PATCH /{id}`；批量设置沿用对应 `PATCH /batch`。
- 队列、批量窗口、日历、配额和告警路由沿用 `PATCH /{id}/enabled`。具体 body、租户和权限以 OpenAPI 为准。
- 不重新增加 `POST .../toggle?enabled=` 或无目标值的反转接口；租户 Pipeline 定义写入已退役，不能因旧迁移清单仍列有该资源而重新开放。

### Resource URL Naming

1. **All resource paths use plural kebab-case.**  
   `GET /api/console/job-definitions`, `GET /api/console/queries/instances`, `GET /api/console/tenants/quota`

2. **Do not use singular for a resource collection**, even if the context is "my tenant" or "meta info".  
   Correct: `/api/console/queries/instances`, `/api/console/tenants/…`  
   Wrong: `/api/console/query/instance`, `/api/console/tenant/…`

3. **Exception — namespace prefixes are singular by convention.**  
   `/api/console/meta/enums` — "meta" here is a namespace qualifier, not a collection.  
   `/api/console/auth/login` — "auth" is a namespace, not a list of auth objects.

### Action (Command) Endpoints

For business commands such as cancel, approve, drain, rerun and replay use the **action suffix pattern**:

```
POST /api/console/{resources}/{id}/{action}
```

Examples:
- `POST /api/console/workers/{workerCode}/drain`
- `POST /api/console/approvals/{approvalNo}/approve`

这些端点表达触发、审批或运行控制意图；重试和幂等键按具体命令契约处理。不能把启停目标字段的设置混作无目标值的反转命令，也不因采用 POST 就取消幂等与审计要求。

### Batch Action Endpoints

Batch operations on the same resource use the **`/batch-{action}`** path pattern (hyphenated, same level as the resource root):

```
POST /api/console/{resources}/batch-{action}
```

Examples:
- `POST /api/console/approvals/batch-approve`
- `POST /api/console/approvals/batch-reject`

**Do not** use a path-separator style (`/batch/approve`). All batch endpoints must use the hyphenated form.

### Summary Table

| Pattern | Example | Correct |
|---------|---------|---------|
| Resource collection | `/api/console/job-definitions` | ✅ plural kebab-case |
| Resource detail | `/api/console/job-definitions/{id}` | ✅ |
| Create resource | `POST /api/console/job-definitions` | ✅ |
| Update resource | `PUT /api/console/job-definitions/{id}` | ✅ full replacement |
| Delete resource | `DELETE /api/console/job-definitions/{id}` | ✅ |
| Set enabled state | `PATCH /api/console/job-definitions/{id}` | ✅ explicit target value |
| Action on resource | `POST /api/console/workers/{workerCode}/drain` | ✅ business command |
| Batch action | `POST /api/console/approvals/batch-approve` | ✅ hyphenated |
| Query namespace | `/api/console/queries/instances` | ✅ plural |
| Meta namespace | `/api/console/meta/enums` | ✅ singular namespace exception |
| ❌ Singular collection | `/api/console/query/instance` | ❌ |
| ❌ Verb path-sep batch | `POST /api/console/approvals/batch/approve` | ❌ |

---

## Current Route Catalog

### Ops

- `POST /api/console/auth/login`
- `POST /api/console/auth/token`
- `GET /api/console/auth/me`
- `GET /api/console/ops/summary`
- `GET /api/console/ops/summary/events`

Default seeded accounts:

| Username | Password | Roles | Description |
|----------|----------|-------|-------------|
| `admin` | `admin123` | `ROLE_ADMIN`, `ROLE_AUDITOR`, `ROLE_TENANT_ADMIN` | Super admin |
| `auditor` | `auditor123` | `ROLE_AUDITOR` | Read-only auditor |
| `config-admin` | `config123` | `ROLE_TENANT_ADMIN` | Configuration manager |
| `tenant-user` | `tenant123` | `ROLE_TENANT_USER` | Tenant business user |

Username is globally unique. Login requires only `username` + `password`; tenant is resolved from the account record automatically.

Minimal login page:

- `GET /console-login.html`

`POST /api/console/auth/login` accepts:

- `username` required
- `password` required
- Username is globally unique; tenant is resolved from the account record automatically, no need to pass `tenantId`.
- Repository does not ship plaintext default passwords; only password hashes are stored in the platform database.

Session rule:

- The same seeded account keeps only one active JWT per tenant.
- A newer `POST /api/console/auth/login` or `POST /api/console/auth/token` replaces the previous JWT for that account.

`GET /api/console/ops/summary` is the first-screen operational snapshot. The server requires **`tenantId` as a query parameter** (not only `X-Tenant-Id`). The response is a typed summary payload inside `CommonResponse` and should be treated as the control plane entry for the console home page. It includes:

- pending approvals
- open alerts and critical alerts
- running and failed jobs
- SLA breach count
- worker online, draining, and offline/decommissioned distribution
- outbox retry backlog and delivery failures

`GET /api/console/ops/summary/events` is the first-screen realtime stream. It emits `ops-summary-updated` payloads with the full `ConsoleOpsSummaryResponse` snapshot after key write actions succeed. The frontend should use it to invalidate or replace the cached summary on the home page.

When the shared realtime channel receives a `summaryRefresh=true` envelope for `ops-summary`, the console consumer reloads the latest summary from the database and emits `ops-summary-updated` instead of forwarding the trigger event verbatim. In other words, the trigger signal is internal, and `ops-summary-updated` is the client-facing data update event.

Query parameters:

- `heartbeatMillis` is optional and controls the SSE keepalive interval.
- `initialSnapshot` is optional and defaults to `true`. When set to `false`, the stream only listens for later updates and does not emit an immediate snapshot after subscription.

Frontend integration rule:

1. Load `GET /api/console/ops/summary?tenantId=...` first and render the initial homepage state from that response.
2. Open `GET /api/console/ops/summary/events?tenantId=...` only after the first snapshot has been rendered.
3. On `ops-summary-updated`, replace the cached summary with the event payload directly when possible.
4. If the UI uses a query/cache layer, `setQueryData` or an equivalent cache replacement is preferred over an unconditional refetch, because the event already carries the full snapshot.
5. Use `heartbeat` only as a keepalive signal. Do not treat it as a data update.
6. If the SSE connection closes or errors out, reconnect automatically and fall back to a summary refetch if the client cannot guarantee event continuity.

Deployment note:

- The console SSE layer uses Redis Pub/Sub as the shared event source. Each `console-api` instance subscribes to the same channel, so every instance sees the same realtime events without sticky session.
- The local SSE hub is still in-process, but it is fed from Redis rather than from a single instance's write path.
- The realtime payload includes `originInstanceId` so the instance that already handled the local write path can ignore its own broadcast echo.
- `BATCH_CONSOLE_INSTANCE_ID` should be set per replica when possible so origin filtering remains stable across restarts.

### Job Definitions

- `GET /api/console/queries/job-definitions`
- `POST /api/console/job-definitions`
- `GET /api/console/job-definitions/{id}`
- `PUT /api/console/job-definitions/{id}`
- `PATCH /api/console/job-definitions/{id}` — enable/disable; body: `EnabledPatchRequest { tenantId, enabled }`
- `PATCH /api/console/job-definitions/batch` — batch enable/disable up to 200; body: `BatchEnabledPatchRequest`
- `POST /api/console/job-definitions/{id}/copy`
- `POST /api/console/job-definitions/{id}/clone` — clone with field overrides via `JobDefinitionCopyRequest` body (jobName, workerGroup, queueCode, scheduleExpr, retryPolicy, etc.)
- All write operations require `ROLE_ADMIN`. Read operations allow `ROLE_AUDITOR`, `ROLE_TENANT_ADMIN`, and `ROLE_TENANT_USER`.
- `copy` uses query params `tenantId` (required) and `newJobCode` (required); the cloned definition is created with `enabled=false`.
- `clone` accepts a JSON body with overridable fields; unset fields inherit from the source definition.

### Workflow Definitions

- `GET /api/console/queries/workflow-definitions`
- `POST /api/console/workflow-definitions`
- `GET /api/console/workflow-definitions/{id}`
- `PUT /api/console/workflow-definitions/{id}`
- `PATCH /api/console/workflow-definitions/{id}` — enable/disable; body: `EnabledPatchRequest { tenantId, enabled }`
- `POST /api/console/workflow-definitions/{id}/validate`
- `GET /api/console/workflow-definitions/events`
- Create and update are transactional: definition, nodes, and edges are persisted or replaced atomically.
- `validate` runs Kahn topological sort and checks for cycles, START/END node presence, and reachability. Returns a validation result payload, not a simple boolean.

### Compatibility Aliases

- `GET /api/console/queries/pipeline-definitions`
- `GET /api/console/queries/pipeline-definitions/{id}`
- `GET /api/console/file-pipeline-observability`
- `GET /api/console/file-pipeline-observability/{id}`
- These are compatibility aliases for older callers. They return the same file pipeline list/detail payloads as `/api/console/queries/file-pipelines` and `/api/console/queries/file-pipelines/{id}`.
- Delete cascades to nodes and edges.
- `GET /api/console/workflow-definitions/events` subscribes to the workflow-definition realtime stream. It emits change signals for create, update, toggle, and delete operations using event types such as `workflow-definition-created`, `workflow-definition-updated`, `workflow-definition-toggled`, and `workflow-definition-deleted`.

### Pipeline Definitions

- `GET /api/console/pipeline-definitions`
- `POST /api/console/pipeline-definitions`
- `GET /api/console/pipeline-definitions/{id}`
- `PUT /api/console/pipeline-definitions/{id}`
- `PATCH /api/console/pipeline-definitions/{id}/enabled`
- `GET /api/console/pipeline-definitions/events`

`GET` 列表/详情与运行观测继续服务历史定义和排障；`POST`、`PUT`、`PATCH /{id}/enabled` 已退役，返回 `STATE_CONFLICT`。新执行不再由租户定义绑定 Pipeline，系统阶段由 Job 类型决定；Job 和 Workflow 仍是独立、联动的定义。
- Create and update are transactional: definition and step list are persisted or replaced atomically.
- Detail response (`PipelineDefinitionDetailResponse`) includes the ordered step list.
- `GET /api/console/pipeline-definitions/events` is the domain-level realtime entry for pipeline editing screens. It subscribes to the same event hub used by the other realtime console streams, but keeps the route close to the pipeline-definition UX.

### Workers

- `POST /api/console/workers/{workerCode}/drain`
- `POST /api/console/workers/{workerCode}/force-offline`
- `POST /api/console/workers/{workerCode}/takeover`
- `POST /api/console/workers/{workerCode}/warmup`
- `GET /api/console/workers/{workerCode}/claimed-tasks`
- `GET /api/console/workers/events`
- `GET /api/console/workers/events` subscribes to worker registry realtime changes. It emits `worker-updated` signals after drain, force-offline, or takeover actions succeed.
- Worker list query is served by `GET /api/console/queries/workers`.
- `takeover` is the explicit manual handoff path: it requeues in-flight tasks and marks the worker decommissioned immediately.
- `force-offline` keeps the stronger ops semantics and should be treated as an emergency offlining command.

### Alerts

- `POST /api/console/alerts/{alertId}/ack`
- `POST /api/console/alerts/{alertId}/silence`
- `POST /api/console/alerts/{alertId}/close`
- `GET /api/console/alerts/events`
- `GET /api/console/alerts/events` subscribes to alert governance realtime changes. It emits `alert-updated` signals after ack, silence, or close actions succeed.
- Alert list query is served by `GET /api/console/queries/alerts`.
- `ack` is the UI-facing confirm action. It maps to backend alert status `ACKED`.
- `silence` maps to backend alert status `SUPPRESSED`.
- `close` maps to backend alert status `CLOSED`.

### Job Instances and Workflow Runs

- `GET /api/console/stream/job-instances/events`
- `GET /api/console/workflow-runs/events`
- `POST /api/console/workflow-definitions/{id}/trigger` — launches a Workflow as the only top-level run target.
- `POST /api/console/jobs/compensations`
- `POST /api/console/jobs/compensate`
- `POST /api/console/jobs/rerun`
- `POST /api/console/jobs/dead-letters/replay`
- `POST /api/console/jobs/tasks/replay`
- `POST /api/console/jobs/partitions/replay`
- `POST /api/console/jobs/catch-up/approve`
- `POST /api/console/jobs/batch-days/{bizDate}/catchup`
- `GET /api/console/stream/job-instances/events` exposes the shared realtime hub for job-instance run-state pages. `GET /api/console/workflow-runs/events` is the domain-specific shortcut for the workflow-run screen.
- `job-instances` emits `job-instance-updated` signals and `workflow-runs` emits `workflow-run-updated` signals after job and workflow-run write actions succeed.

### Outbox

- `GET /api/console/stream/outbox-retries/events`
- `GET /api/console/stream/outbox-deliveries/events`
- `GET /api/console/stream/outbox-retries/events` subscribes to outbox retry activity and emits `outbox-retry-updated` signals.
- `GET /api/console/stream/outbox-deliveries/events` subscribes to outbox delivery activity and emits `outbox-delivery-updated` signals.

### Instances

- `POST /api/console/instances/{id}/cancel`
- `POST /api/console/instances/{id}/terminate`
- `POST /api/console/instances/{id}/partitions/retry-failed`
- `POST /api/console/instances/partitions/{id}/cancel`
- `POST /api/console/instances/partitions/{id}/retry`
- `cancel` on an instance is allowed only for `CREATED`, `WAITING`, or `READY` states.
- `terminate` on an instance is allowed only for `RUNNING` state.
- `cancel` on a partition follows the same allowed states as instance cancel.
- `retry` on a partition is allowed only for `FAILED` state; `retryCount` is incremented.
- `retry-failed` on an instance retries all current `FAILED` partitions and returns `requested/retried/conflicts/partitionIds`; each partition still uses optimistic locking.
- All operations use optimistic locking via `version`.

### Triggers

- `GET /api/console/ops/triggers`
- `POST /api/console/ops/triggers/{workflowCode}/register`
- `POST /api/console/ops/triggers/{workflowCode}/unregister`
- `POST /api/console/ops/triggers/{workflowCode}/pause`
- `POST /api/console/ops/triggers/{workflowCode}/resume`
- All actions require `tenantId` and address the tenant's Workflow schedule; Console proxies to `/api/triggers/management/workflow/{action}` with `workflowCode`.
- `register` loads the enabled Workflow definition and reconciles its Quartz trigger; safe to call again to update an existing trigger.
- `unregister` removes the Workflow schedule from Quartz; it does not affect the Workflow definition or existing Workflow Runs.
- Trigger list response includes `tenantId`, `workflowCode`, `status`, `previousFireTime`, and `nextFireTime` per Workflow.

### Meta

- `GET /api/console/meta/enums`
- `GET /api/console/meta/queues`
- `GET /api/console/meta/calendars`
- `GET /api/console/meta/windows`
- `GET /api/console/meta/worker-groups`
- `enums` returns all platform enum dictionaries. Each key maps to an ordered `[{code, label}]` list:

  | Key | 说明 |
  |---|---|
  | `triggerType` | 单次实例的实际触发来源（API / MANUAL / EVENT / CATCH_UP / SCHEDULED / RERUN）|
  | `scheduleType` | 作业定义的时间调度方式（CRON / FIXED_RATE / MANUAL）；`MANUAL` 表示无自动时间计划，不表示事件来源 |
  | `triggerMode` | 作业定义声明的触发入口分类（SCHEDULED / API / MANUAL / EVENT / MIXED）；不替代单次实例的 `triggerType` |
  | `catchUpPolicy` | 补跑策略 |
  | `jobType` | 作业类型 |
  | `shardStrategy` | 分片策略 |
  | `retryPolicy` | 重试策略 |
  | `taskStatus` | 任务状态 |
  | `partitionStatus` | 分区状态 |
  | `instanceStatus` | 作业实例状态 |
  | `workflowType` | 工作流类型 |
  | `workflowNodeType` | 工作流节点类型 |
  | `edgeType` | 工作流边类型 |
  | `workflowRunStatus` | 工作流运行状态 |
  | `pipelineType` | 流水线类型 |
  | `channelType` | 文件通道类型 |
  | `authType` | 通道认证类型 |
  | `receiptPolicy` | 回执策略 |
  | `fileTemplateType` | 文件模板类型 |
  | `fileTemplateFormat` | 文件格式 |
  | `endStrategy` | 批量窗口结束策略 |
  | `outOfWindowAction` | 窗口外动作 |
  | `holidayStrategy` | 节假日顺延规则 |
  | `dayType` | 日历日类型 |
  | `queueType` | 资源队列类型 |
  | `priorityPolicy` | 优先级策略 |
  | `severity` | 告警级别 |
  | `alertStatus` | 告警状态（OPEN / ACKED / SUPPRESSED / CLOSED）|
  | `approvalStatus` | 审批状态 |
  | `approvalType` | 审批类型（CATCH_UP / COMPENSATION / DLQ_REPLAY / DOWNLOAD）|
  | `configStatus` | 配置发布状态 |
  | `workerStatus` | Worker 注册状态 |
  | `outboxPublishStatus` | Outbox 投递状态 |
  | `aiPromptCategory` | AI Prompt 分类 |
- `queues`, `calendars`, and `windows` return simplified lists (`code` + `name`) for use as dropdown options; all require `tenantId` query param.
- `worker-groups` returns deduplicated group codes from active worker registrations.
- All meta endpoints allow `ROLE_ADMIN`, `ROLE_AUDITOR`, `ROLE_TENANT_ADMIN`, and `ROLE_TENANT_USER`.

### Queues

- `GET /api/console/queues`
- `POST /api/console/queues`
- `PUT /api/console/queues/{id}`
- `PATCH /api/console/queues/{id}/enabled`
- All write operations require `ROLE_ADMIN`.
- `queue_code` uniqueness is enforced on create.

### Batch Windows

- `GET /api/console/batch-windows`
- `POST /api/console/batch-windows`
- `PUT /api/console/batch-windows/{id}`
- `PATCH /api/console/batch-windows/{id}/enabled`
- All write operations require `ROLE_ADMIN`.
- `window_code` uniqueness is enforced on create.
- Window definition includes start/end time, cross-day policy, and out-of-window action.

### Calendars

- `GET /api/console/calendars`
- `POST /api/console/calendars`
- `PUT /api/console/calendars/{id}`
- `PATCH /api/console/calendars/{id}/enabled`
- `GET /api/console/calendars/{id}/holidays`
- `POST /api/console/calendars/{id}/holidays`
- `PUT /api/console/calendars/{id}/holidays/{holidayId}`
- `DELETE /api/console/calendars/{id}/holidays/{holidayId}`
- `calendar_code` uniqueness is enforced on create.
- Holiday create supports batch import (multiple entries in one request body).
- Holiday operations validate calendar tenant ownership before write.

### Scheduler

- `GET /api/console/scheduler/status`
- `POST /api/console/scheduler/pause-all`
- `POST /api/console/scheduler/resume-all`
- `GET /api/console/scheduler/snapshot`
- `GET /api/console/scheduler/snapshot/history`
- `status` returns one of `STARTED`, `PAUSED`, `STANDBY`, or `SHUTDOWN`.
- `pause-all` / `resume-all` apply globally to all Quartz triggers; use with caution in production.
- Scheduler snapshot responses keep the stable display slices `policies / queues / workers`; the frontend should treat those lists as the primary render contract.

### Quota Policies

- `GET /api/console/quota-policies`
- `POST /api/console/quota-policies`
- `PUT /api/console/quota-policies/{id}`
- `PATCH /api/console/quota-policies/{id}/enabled`
- All write operations require `ROLE_ADMIN`.
- `policy_code` uniqueness is enforced on create.
- Policy definition includes concurrent cap, QPS, fair-share configuration, burst limit, and sliding window hours.

### Workflow Runs

- `POST /api/console/workflow-runs/{id}/cancel`
- `POST /api/console/workflow-runs/{id}/terminate`
- `POST /api/console/workflow-runs/{id}/skip-node`
- `cancel` is allowed for `CREATED` or `RUNNING` states → transitions to `TERMINATED`.
- `terminate` is allowed for `RUNNING` state → transitions to `TERMINATED`.
- `skip-node` requires `nodeCode` query param and is allowed only for `FAILED` nodes → transitions to `SKIPPED`.

### Dashboard

- `GET /api/console/dashboard/job-stats`
- `GET /api/console/dashboard/trigger-stats`
- `GET /api/console/dashboard/worker-load`
- `GET /api/console/dashboard/alert-trend`
- `GET /api/console/dashboard/sla-compliance`
- `GET /api/console/dashboard/sla-report` — per-job SLA breakdown: avg/max duration, success/failure/breach counts and `slaTotalWithSla` denominator
- `GET /api/console/dashboard/execution-progress` — execution progress by `jobCode` + `bizDate`, returns instance partition completion percentage
- `GET /api/console/dashboard/tenant-usage` — tenant resource usage: job/workflow/channel/template definition counts + recent instance/file counts (`days` defaults to `30`)
- `GET /api/console/dashboard/realtime-trends` — sub-day 15-minute / 1-hour bucketed trends for job statuses, alert severities, and SLA outcomes (`windowHours` defaults to `24`, `bucketMinutes` defaults to `60`)
- `GET /api/console/dashboard/period-comparison` — period-over-period comparison (current `days` vs previous `days`, defaulting to `1` for today vs yesterday) covering job totals, failures, alerts, SLA breaches, and SLA attainment rate delta
- All endpoints require `tenantId` query param. `days` defaults to `7` where applicable (except `tenant-usage` which defaults to `30` and `period-comparison` which defaults to `1`).
- `job-stats`: instance status distribution + daily execution trend.
- `trigger-stats`: trigger type distribution + daily trend.
- `worker-load`: worker status/group distribution + active partition breakdown + per-worker slot capacity (`currentLoad` / `maxConcurrent` / `utilizationPercent`) and overall capacity summary.
- `alert-trend`: alert severity distribution + daily trend.
- `sla-compliance`: violation/on-time counts + `totalWithSla` denominator + average duration + daily trend. A formal terminal instance with an SLA deadline but no finish time stays in the denominator and neither classified count.
- Allow `ROLE_ADMIN`, `ROLE_AUDITOR`, `ROLE_TENANT_ADMIN`, and `ROLE_TENANT_USER`.

### File Channels

- `GET /api/console/file-channels`
- `POST /api/console/file-channels`
- `GET /api/console/file-channels/{id}`
- `PUT /api/console/file-channels/{id}`
- `PATCH /api/console/file-channels/{id}` — enable/disable; body: `EnabledPatchRequest { tenantId, enabled }`
- Read requires `ROLE_ADMIN`, `ROLE_TENANT_ADMIN`, or `ROLE_AUDITOR`. Write requires `ROLE_TENANT_ADMIN` or above. Delete requires `ROLE_ADMIN`.

### File Templates

- `GET /api/console/file-templates`
- `POST /api/console/file-templates`
- `POST /api/console/file-templates/mapping-draft`
  - EXPORT 未提供 SQL 时仅生成字段及查询参数草案，须根据真实业务关系补充同时过滤 `:tenantId`、`:batchNo` 且返回游标列的查询；显式 SQL 原样保留。
- `GET /api/console/file-templates/{id}`
- `PUT /api/console/file-templates/{id}`
- `PATCH /api/console/file-templates/{id}` — enable/disable; body: `EnabledPatchRequest { tenantId, enabled }`
- Same permission rules as File Channels.

### Jobs

- Job manual launches use `POST /api/console/workflow-definitions/{id}/trigger` with the Job's managed single-job Workflow ID; no JobCode root launch or batch Job root launch is exposed.
- `POST /api/console/jobs/compensations`
- `POST /api/console/jobs/compensate`
- `POST /api/console/jobs/rerun`
- `POST /api/console/jobs/dead-letters/replay`
- `POST /api/console/jobs/tasks/replay`
- `POST /api/console/jobs/partitions/replay`
- `POST /api/console/jobs/catch-up/approve`
- `POST /api/console/jobs/batch-days/{bizDate}/catchup`

### Approvals

- `POST /api/console/approvals/{approvalNo}/approve`
- `POST /api/console/approvals/{approvalNo}/reject`
- `POST /api/console/approvals/batch-approve`
- `POST /api/console/approvals/batch-reject`
- Approval query views should use `ConsoleApprovalCommandResponse` and `ConsoleBatchApprovalResultResponse`, not raw entities.

### Config

- `GET /api/console/config/releases`
- `GET /api/console/config/governance` — 返回所有生产配置绑定点的来源、生效方式、敏感级别与滚动重启要求
- `POST /api/console/config/releases`
- `GET /api/console/config/releases/{releaseId}`
- `POST /api/console/config/releases/{releaseId}/publish`
- `POST /api/console/config/releases/{releaseId}/gray`
- `POST /api/console/config/releases/{releaseId}/rollback`

上述三个状态动作必须携带 `expectedVersionNo`。服务端同时校验目标记录版本、同
`(tenantId, configType, configKey)` 的最新版本以及当前状态 CAS；旧页面、旧版本或并发动作返回
`STATE_CONFLICT`。响应额外返回配置来源、生效方式、是否需要滚动重启和实例确认状态；
`CONFIRMATION_REQUIRED` 不等价于已被所有运行实例采用。
- `GET /api/console/config/secrets`
- `GET /api/console/config/secrets/{secretVersionId}`
- `POST /api/console/config/secrets/rotate`
- `POST /api/console/config/secrets/{secretVersionId}/revoke` — 管理员紧急撤销指定租户密钥版本；请求携带 `Idempotency-Key` 和撤销原因，响应仅含版本状态与撤销元数据，不返回密钥载荷。
- `GET /api/console/config/dependencies` — query config item dependencies; params: `tenantId`, `configType` (QUEUE / CALENDAR / WINDOW / WORKER_GROUP), `configCode`
- `GET /api/console/config/releases/diff` — diff two release versions; params: `tenantId`, `releaseIdA`, `releaseIdB`
- `GET /api/console/config/change-logs`
- `GET /api/console/config/file-templates/excel/template`
- `GET /api/console/config/file-templates/excel/export`
- `POST /api/console/config/file-templates/excel/upload`
- `GET /api/console/config/file-templates/excel/preview/{uploadToken}`
- `GET /api/console/config/file-templates/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/file-templates/excel/apply/{uploadToken}`
- `GET /api/console/config/file-channels/excel/template`
- `GET /api/console/config/file-channels/excel/export`
- `POST /api/console/config/file-channels/excel/upload`
- `GET /api/console/config/file-channels/excel/preview/{uploadToken}`
- `GET /api/console/config/file-channels/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/file-channels/excel/apply/{uploadToken}`
- `GET /api/console/config/workflows/excel/template`
- `GET /api/console/config/workflows/excel/export`
- `POST /api/console/config/workflows/excel/upload`
- `GET /api/console/config/workflows/excel/preview/{uploadToken}`
- `GET /api/console/config/workflows/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/workflows/excel/apply/{uploadToken}`
- `GET /api/console/config/job-definitions/excel/template`
- `GET /api/console/config/job-definitions/excel/export`
- `POST /api/console/config/job-definitions/excel/upload`
- `GET /api/console/config/job-definitions/excel/preview/{uploadToken}`
- `GET /api/console/config/job-definitions/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/job-definitions/excel/apply/{uploadToken}`
- `GET /api/console/config/alert-routings/excel/template`
- `GET /api/console/config/alert-routings/excel/export`
- `POST /api/console/config/alert-routings/excel/upload`
- `GET /api/console/config/alert-routings/excel/preview/{uploadToken}`
- `GET /api/console/config/alert-routings/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/alert-routings/excel/apply/{uploadToken}`
- `GET /api/console/config/batch-windows/excel/template`
- `GET /api/console/config/batch-windows/excel/export`
- `POST /api/console/config/batch-windows/excel/upload`
- `GET /api/console/config/batch-windows/excel/preview/{uploadToken}`
- `GET /api/console/config/batch-windows/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/batch-windows/excel/apply/{uploadToken}`
- `GET /api/console/config/business-calendars/excel/template`
- `GET /api/console/config/business-calendars/excel/export`
- `POST /api/console/config/business-calendars/excel/upload`
- `GET /api/console/config/business-calendars/excel/preview/{uploadToken}`
- `GET /api/console/config/business-calendars/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/business-calendars/excel/apply/{uploadToken}`
- `GET /api/console/config/pipeline-definitions/excel/template`
- `GET /api/console/config/pipeline-definitions/excel/export`
- `POST /api/console/config/pipeline-definitions/excel/upload`
- `GET /api/console/config/pipeline-definitions/excel/preview/{uploadToken}`
- `GET /api/console/config/pipeline-definitions/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/pipeline-definitions/excel/apply/{uploadToken}`
- `GET /api/console/config/resource-queues/excel/template`
- `GET /api/console/config/resource-queues/excel/export`
- `POST /api/console/config/resource-queues/excel/upload`
- `GET /api/console/config/resource-queues/excel/preview/{uploadToken}`
- `GET /api/console/config/resource-queues/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/resource-queues/excel/apply/{uploadToken}`
- `GET /api/console/config/quota-policies/excel/template`
- `GET /api/console/config/quota-policies/excel/export`
- `POST /api/console/config/quota-policies/excel/upload`
- `GET /api/console/config/quota-policies/excel/preview/{uploadToken}`
- `GET /api/console/config/quota-policies/excel/preview/{uploadToken}/workbook`
- `POST /api/console/config/quota-policies/excel/apply/{uploadToken}`
- Config list views should use typed response DTOs for releases, secrets, and change logs.
- Excel maintenance currently covers 10 editable config domains: `file template`, `file channel`, `workflow`, `job definition`, `alert routing`, `batch window`, `business calendar`, `pipeline definition`, `resource queue`, and `tenant quota policy`.
- Each editable Excel domain follows the same HTTP shape: `template -> export -> upload -> preview -> preview workbook -> apply`.
- `GET /preview/{uploadToken}/workbook` downloads a corrected workbook family that includes populated `VALIDATION` rows and cell comments pointing at the failing cells.
- The preview workbook is intentionally re-importable: comments and extra sheets must not break a subsequent `upload`.
- Excel maintenance for `file template config` and `file channel config` follows the dedicated adapter flow with single-sheet maintenance semantics.
- Excel maintenance for `resource queue`, `tenant quota policy`, `batch window`, and `alert routing` follows the same single-sheet maintenance flow.
- Excel maintenance for `workflow definition / node / edge`, `business calendar / holiday`, and `pipeline definition / step definition` follows the same dedicated adapter flow but keeps multiple sheets aligned by shared keys.
- Excel maintenance for the safe subset of `job definition` follows the same dedicated adapter flow, but only allows white-listed mutable columns and update-only apply semantics.
- Export workbooks for editable Excel flows must stay as recoverable templates: data sheet first, then README / DICT / VALIDATION sheets, so users can edit and re-upload the same file family.
- Preview workbook generation is read-only: it reflects validation findings from the current upload session and does not write configuration data.
- `GET /api/console/reports/excel/config-releases`
- `GET /api/console/reports/excel/secrets`
- `GET /api/console/reports/excel/change-logs`
- `GET /api/console/reports/excel/audits`
- `GET /api/console/reports/excel/scheduler-snapshot`
- `GET /api/console/reports/excel/scheduler-history`
- `GET /api/console/reports/excel/workers`
- `GET /api/console/reports/excel/outbox-retries`
- `GET /api/console/reports/excel/outbox-deliveries`
- Report Excel exports are export-only snapshots or logs. They do not accept upload / preview / apply flows.

### Tenant Management

- `GET /api/console/tenants` — list tenants (keyword, status filter, paginated)
- `GET /api/console/tenants/{tenantId}` — tenant detail
- `POST /api/console/tenants` — create tenant
- `PUT /api/console/tenants/{tenantId}` — update tenant name / description
- `POST /api/console/tenants/{tenantId}/suspend` — suspend tenant
- `POST /api/console/tenants/{tenantId}/activate` — reactivate tenant
- Tenant is the platform-level isolation unit. Must exist in `batch.tenant` before any config can be pushed.
- `tenantId` format: `^[a-z0-9][a-z0-9\-]*[a-z0-9]$` (lowercase, alphanumeric, hyphens).
- `status` values: `ACTIVE`, `SUSPENDED`.
- `GET` list requires `ROLE_ADMIN`, `ROLE_TENANT_ADMIN`, or `ROLE_AUDITOR`; the cross-tenant auditor permission supports the tenant switcher and does not grant access to tenant details. `GET` detail requires `ROLE_ADMIN` or `ROLE_TENANT_ADMIN`. All write operations require `ROLE_ADMIN`.
- Response fields: `id`, `tenantId`, `tenantName`, `status`, `description`, `createdBy`, `createdAt`, `updatedAt`.

### User Account Management

- `GET /api/console/users` — list accounts (tenantId filter, keyword search by username/displayName, paginated)
- `GET /api/console/users/{id}` — account detail
- `PUT /api/console/users/{id}` — update displayName and authoritiesCsv
- `POST /api/console/users/{id}/reset-password` — reset password (Argon2id hash stored, raw password never persisted)
- `POST /api/console/users/{id}/enable` — enable account
- `POST /api/console/users/{id}/disable` — disable account
- All operations require `ROLE_ADMIN` or `ROLE_TENANT_ADMIN`. Tenant administrators are forced to their authenticated tenant and may grant only `ROLE_TENANT_ADMIN` or `ROLE_TENANT_USER`; cross-tenant targets and platform roles are rejected.
- `username` is globally unique (case-insensitive). Format: alphanumeric + `.` `_` `-`, min 2 chars.
- `authoritiesCsv` is a comma-separated list containing only `ROLE_ADMIN`, `ROLE_AUDITOR`, `ROLE_TENANT_ADMIN`, or `ROLE_TENANT_USER`; default is `ROLE_TENANT_USER`.
- Password minimum 8 characters; only the Argon2id hash is stored, raw password is discarded after hashing.
- Response fields: `id`, `tenantId`, `username`, `displayName`, `authoritiesCsv`, `enabled`, `createdAt`, `updatedAt`. `passwordHash` is never exposed.
- Create request fields: `tenantId` (required), `username` (required), `displayName`, `password` (required, min 8), `authoritiesCsv`.
- The seeded default accounts (see Ops section) are `admin`, `auditor`, `config-admin`, `tenant-user` under `default-tenant`.

### 作业包权限与事务

- `POST /api/console/jobs/bundle/create`、`POST /api/console/jobs/bundle/import`及`GET /api/console/jobs/bundle/export`均受现有`ROLE_ADMIN`服务端权限约束；前端打包向导、导入与导出入口遵循同一边界。
- 租户管理员仍可使用普通作业定义新建/编辑入口；不能将其权限外推到包含其他配置类别的作业包。
- 打包新建只处理当前目标，导入按目标租户独立严格事务；前端上下文改变只使旧反馈失效，不取消已经发送的业务操作。

### 租户配置初始化

- `POST /api/console/config/tenant-init`，需要 `ROLE_ADMIN` 和 `Idempotency-Key`。
- `targetTenantIds` 必填、最多50个，元素不得为null或空白；不会在省略时广播到全部活跃租户。
- `SKIP_EXISTING` 默认只创建缺失项；`UPSERT` 更新已有项并创建缺失项；`dryRun=true` 只预判，不写配置或创建托管Workflow。
- 创建或覆盖 Workflow 时，提交的节点必须包含非 null 的 `nodeName`；正式执行和 `dryRun` 均按逐项结果报告缺失名称，跳过已存在项时不校验未执行的配置。
- Workflow 节点名称和连线条件表达式分别最多 256 和 1024 个 Unicode 码点，与 PostgreSQL `varchar` 的字符口径一致。普通创建与完整更新在请求校验阶段拒绝超长值；租户配置初始化对实际创建或覆盖的条目在正式执行和 `dryRun` 中按逐项失败报告，`SKIP_EXISTING` 跳过的条目不校验；Excel 配置包在预检阶段标记超长行。
- 支持九类配置：作业、Workflow、文件渠道、文件模板、资源队列、批量窗口、业务日历、配额和告警路由；历史Pipeline定义不再作为配置资源接收。
- 初始化与作业包导入在首个目标事务前检查全部目标身份；目标元素非法返回HTTP400，先前合法目标也不得写入。
- 每个目标租户独立事务；严格包已确认回滚记为该租户失败，事务提交或连接结果未知则向上传播并停止后续目标，不能把错误当作未执行后重做整批。
- Workflow实际替换图时，`nodeParams` 中的敏感字段掩码仅从目标租户同一定义、同一节点编码和字段恢复；新图无法恢复时按条目失败处理。旧图在同一事务内替换，版本快照读取已保存图。未提交节点列表时保留原图；提交列表但节点省略参数仍按完整图语义清空。
- Workflow节点配置包保留 `crossDayDependencies`（ADR-018 JSON数组字符串）和 `crossDayDependencyTimeoutSeconds`，导出、JSON导入、节点落库与版本快照使用同一声明。超时0表示永久等待，未传取86400秒；完整图替换时省略跨日声明会清空该声明。
- 响应包含 `batchOperationId`、逐租户及逐条目结果。HTTP成功或租户级成功不替代条目失败计数，完整成功后界面才提示完成。
- 实际应用 Job `defaultParams` 时，`UPSERT` 中敏感字段的 `****` 掩码只恢复目标租户同一字段已有值；新建或无法恢复时，该项以 `error.config.masked_secret_requires_value` 失败。非严格请求保留其它成功项，严格请求回滚同租户整包。更新省略该字段保持原值；`dryRun` 仍只预判，不证明掩码能够恢复。

### 租户配置复制

- `POST /api/console/config/tenant-copy`，需要 `ROLE_ADMIN` 和 `Idempotency-Key`。
- 请求包含 `sourceTenantId`、`targetTenantIds`（最多50个），可选 `configTypes`、`jobCodes`、`mode` 和 `dryRun`。
- `configTypes` 为空时包含全部九类；可用值为 `JOB_DEFINITION`、`WORKFLOW_DEFINITION`、`FILE_CHANNEL`、`FILE_TEMPLATE`、`RESOURCE_QUEUE`、`BATCH_WINDOW`、`BUSINESS_CALENDAR`、`QUOTA_POLICY`、`ALERT_ROUTING`。
- 指定 `jobCodes` 时构建所列作业的依赖配置包；复制通过严格初始化按目标租户执行，响应结构与初始化相同。租户/作业元素不得为null或空白，配置类型元素不得为null；可选空集合仍表示原先的全部范围。
- 源租户不能同时作为目标；重合返回HTTP400，读取和写入目标配置均不执行。类型兼容解析使用固定Locale，不随部署主机语言变化。
- 配置包读取当前配置完整集合，Workflow每编码只带最高版本及其节点/边，停用状态保留；不能套用普通列表的200条分页。导入按精确编码定位，不使用列表模糊搜索选择写入对象。渠道复制去除环境端点和凭据，目标环境信息需要单独核对。

### 配置批操作原请求回查

- 租户复制、作业包创建和作业包导入的正式请求使用原 `Idempotency-Key` 登记后，可通过 `GET /api/console/config/batch-operation` 只读核对。调用需要 `ROLE_ADMIN`，服务端同时校验 `auditTenantId` 的租户访问权限。
- 查询参数 `operationKind` 分别为 `TENANT_COPY`、`JOB_BUNDLE_CREATE`、`JOB_BUNDLE_IMPORT`；`auditTenantId` 对应复制的源租户或作业包请求所属租户。请求头使用原 `Idempotency-Key` 和原 `X-Tenant-Id`；原请求未发送租户头时查询也不发送。身份还包含原 POST 路径和应用上下文路径，不能以当前查询的 GET 路径代替。
- 响应按原目标顺序返回 `targets`，包含每项 `ordinal`、`tenantId`、`status` 和 `result`；重复目标在原顺序中分别保留。目标配置提交的回执与对应目标事务共同提交；已确认回滚与提交结果未知分别处理。
- 总体 `COMPLETE` 只表示各项目标回执齐全；各项是否业务成功仍须查看 `result.success` 及其明细。缺少或无法确认回执的项目为 `UNKNOWN`、`result` 为 null；总体存在未知项目时为 `UNKNOWN`。
- 找不到登记或操作类型不匹配返回 HTTP 404；缺少或空的原键、无效类型返回 HTTP 400。`UNKNOWN` 和 404 均不能证明原操作没有执行，也不能作为自动重做的依据。回查不会重新应用配置或自动执行缺失目标。
- 该能力适用于已登记的带键正式请求；上线前的历史请求、无键开发旁路和 `dryRun` 不保证有可查记录。普通租户初始化以及跨环境配置同步仍分别遵循自身契约，不能把此回查外推到其他入口。

### 租户配置差异、Overlay与作业矩阵

- 只读端点为 `POST /api/console/config/tenant-copy/preview`、`POST /api/console/config/tenant-overlay/preview` 和 `POST /api/console/config/tenant-config-matrix`，需要 `ROLE_ADMIN`，不需要写入幂等键。
- 差异预览返回新增、更新、未变和候选删除项及影响提示；Overlay以源租户为基础包，只将新增和更新项放入 `overlayBundle`，候选删除不自动执行。
- 矩阵按同一 `jobCode` 比较调度、队列、窗口、日历、Worker分组、模板和渠道。`baselineTenantId` 缺省时使用首个租户，可显式指向展示列表之外；服务仍读取其事实，响应行只属于请求的 `tenantIds`。
- 作业依赖优先解析参数中的显式模板/渠道引用，无显式引用时才保留 `bizType` 兼容兜底。历史执行参数键不是可新建的Pipeline配置资源。
- 预览与矩阵读取完整集合；输入、账号或面板变化后，旧预览失效，不可用于确认另一组目标。

### Files

- `POST /api/console/files/archive`
- `DELETE /api/console/files/{fileId}` — delete a file record
- `POST /api/console/files/redispatch` — 仅关联任务为 FAILED 且父作业及 Workflow 允许派发时受理；外部结果未知须先核对。须根据 DISPATCH 任务步骤的文件关联及任务载荷中的渠道确定唯一目标；关联缺失、目标不一致或存在多个匹配任务时返回状态冲突。一次失败尝试只能复位一次，后续明确失败后再次重派使用新事件身份。
- `POST /api/console/files/presign-download`
- `POST /api/console/files/arrival-groups/action`
- `POST /api/console/files/presign-upload`
- `PUT /api/console/files/{fileId}/content`
- `POST /api/console/files/{fileId}/confirm-arrival`
- `GET /api/console/files/{fileId}/download`
- `GET /api/console/files/{fileId}/errors/export` — export file error records as CSV (param: `tenantId`, optional `errorStage`)
- File operation endpoints use `ConsoleFileOperationResponse`. `POST /api/console/files/presign-download` uses `ConsolePresignDownloadResponse`, where `approvalNo` and `downloadUrl` are mutually exclusive and one side may be `null` depending on whether the request goes through approval submission or direct presign execution.
- Download success responses are raw file bytes with `Content-Disposition: attachment`; validation or state errors still return the normal JSON error envelope via the global exception handler.

### AI

[Console AI 设计导航](../plans/ai-integration-plan-2026-07-10.md#console-ai-设计导航) · [只读权限与实施范围](../architecture/adr/ADR-045-console-ai-ops-assistant.md#诊断实施边界)

- `POST /api/console/ai/chat/stream` — SSE 对话；完成事件携带最终 `AiChatResponse`。
- `POST /api/console/ai/chat/stream/{requestId}/cancel` — 取消当前操作者的活动流。
- `GET /api/console/ai/conversations?limit=` — current user's conversations; session persistence must be enabled.
- `GET /api/console/ai/conversations/{conversationId}/turns?beforeTurnNo=&limit=` — owner-scoped history, newest first.
- `DELETE /api/console/ai/conversations/{conversationId}` — delete the current user's conversation and cascading turns.
- `GET /api/console/ai/cost-summary?month=YYYY-MM` — estimated token cost, reservations and monthly tenant cap for a UTC month.
- Page context schema `v1` permits only `pageType`, `objectType` and `objectId`; it does not authorize object access or trigger server-side data reads.
- Session persistence is disabled by default. When enabled, an explicit 1..3650 day retention period is required, security bypass mode is rejected, and content is encrypted with the platform AES-GCM/KMS service before storage.
- Cost is calculated from provider-reported tokens and deployment-configured USD per-million-token rates. No configured rate means `UNPRICED`; a configured monthly cap without valid rates prevents startup. Costs are estimates, not vendor invoice reconciliation.

### System Parameters

- `GET /api/console/system-parameters` — list all parameters for tenant
- `GET /api/console/system-parameters/value` — get single parameter value by `key`
- `PUT /api/console/system-parameters` — upsert parameter (body: `key`, `value`, `description`)
- `DELETE /api/console/system-parameters` — delete parameter by `key`
- All endpoints require `ROLE_ADMIN`.
- Parameters are cached in Redis (`sys-param:{tenantId}:{key}`, TTL 30min); writes invalidate cache immediately.

### Webhooks

- `GET /api/console/webhooks` — list webhook subscriptions for tenant
- `GET /api/console/webhooks/{id}` — subscription detail
- `POST /api/console/webhooks` — create subscription (body: `name`, `callbackUrl`, `eventTypes[]`, `secret`, `enabled`); `secret` is write-only and is never returned by list/detail responses
- `PUT /api/console/webhooks/{id}` — update subscription
- `DELETE /api/console/webhooks/{id}` — delete subscription
- `GET /api/console/webhooks/delivery-logs` — query delivery log history (`subscriptionId` optional, `limit` default 20)
- Webhook delivery uses HMAC-SHA256 signature in `X-Webhook-Signature` header; payload is JSON with `eventType`, `tenantId`, `payload`, `timestamp`.
- Delivery retries up to 3 times with exponential backoff (2s, 4s, 8s).
- Permissions: read endpoints allow `ROLE_ADMIN`, `ROLE_TENANT_ADMIN`, `ROLE_TENANT_USER`; create/update/delete require `ROLE_ADMIN` or `ROLE_TENANT_ADMIN`.

### Resource Tags

- `GET /api/console/tags` — list tags for a specific resource (`resourceType`, `resourceCode` required)
- `GET /api/console/tags/search` — search resources by tag (`tagKey` required, `tagValue` optional)
- `GET /api/console/tags/keys` — list all distinct tag keys for tenant
- `POST /api/console/tags` — upsert tag (body: `resourceType`, `resourceCode`, `tagKey`, `tagValue`)
- `DELETE /api/console/tags` — delete single tag (`resourceType`, `resourceCode`, `tagKey` required)
- `DELETE /api/console/tags/all` — delete all tags for a resource
- Supported `resourceType` values: `JOB`, `WORKFLOW`, `FILE_CHANNEL`, `FILE_TEMPLATE`.
- Permissions: `ROLE_ADMIN`, `ROLE_TENANT_ADMIN`.

### API Keys

- `GET /api/console/api-keys` — list all API keys for tenant (key hash only, no raw key)
- `GET /api/console/api-keys/{id}` — API key detail
- `POST /api/console/api-keys` — create API key (body: `keyName`, `scopes`, `expiresAt`); returns raw key **once only**
- `DELETE /api/console/api-keys/{id}` — revoke API key (requires `ROLE_ADMIN`)
- Raw key is a `bk_`-prefixed Base64 token; only the SHA-256 hash and 8-char prefix are stored.
- List/detail/create: `ROLE_ADMIN`, `ROLE_TENANT_USER`. Revoke: `ROLE_ADMIN` only.

### Kafka Lag

- `GET /api/console/ops/kafka-lag` — query Kafka consumer group lag for batch-related topics

### Governance

- `GET /api/console/ops/governance` — list circuit breaker / rate limit parameters
- `POST /api/console/ops/governance` — update governance parameter
- `POST /api/console/ops/governance/reset` — reset to default

### Outbox Ops

- `GET /api/console/ops/outbox/stats` — outbox event statistics (pending / failed / delivered counts)
- `POST /api/console/ops/outbox/cleanup` — clean up delivered/expired outbox events
- `POST /api/console/ops/outbox/republish` — 人工重投 FAILED / GIVE_UP 事件；仅 ADMIN / TENANT_ADMIN 可写，租户管理员受自身租户约束。

Outbox cleanup 同样只允许 ADMIN / TENANT_ADMIN；AUDITOR 仅保留统计读取。重投返回 `tenantId`、`requestedCount` 和 `resetCount`，成功受理数以 `resetCount` 为准。记录在请求前已转为发布中/已发布时，可以 HTTP 成功但重置数为零；界面不能将其显示为实际重投成功。

### Archive Policies

- `GET /api/console/ops/archive-policies` — list archive/cleanup policies
- `PUT /api/console/ops/archive-policies` — upsert archive/cleanup policy

### Cluster Diagnostic

- `GET /api/console/ops/cluster-diagnostic` — full cluster health check
- `GET /api/console/ops/cluster-diagnostic/shedlock` — ShedLock lease status
- `GET /api/console/ops/cluster-diagnostic/workers` — worker consistency
- `GET /api/console/ops/cluster-diagnostic/outbox` — outbox health

### Tenant Self-Service

- `GET /api/console/tenants/quota` — tenant quota policies
- `GET /api/console/tenants/usage` — tenant usage metrics
- `POST /api/console/tenants/quota/request` — request quota change (stored as system parameter; returns request key)

Request body:

```json
{
  "field": "maxConcurrentJobs",
  "requestedValue": 200,
  "reason": "业务增长，需要提升并发额度"
}
```

Notes:

- `field` should match quota policy code returned by `GET /api/console/tenants/quota` (e.g. `items[].policyCode`)
- `requestedValue` must be a positive integer

### Self-Service Jobs

- `POST /api/console/self-service/jobs/rerun-request` — submit rerun via approval
- `POST /api/console/self-service/jobs/compensation-request` — submit compensation via approval

### Event Catalog

- `GET /api/console/event-catalog/event-types` — subscribable event types (includes `ALERT_ESCALATED` for alert-escalation subscriptions)
- `GET /api/console/event-catalog/topics` — Kafka topic directory

### Queries

- `GET /api/console/queries/audits`
- `GET /api/console/queries/execution-logs`
- `GET /api/console/queries/alerts`
- `GET /api/console/queries/approvals`
- `GET /api/console/queries/files`
- `GET /api/console/queries/files/summary` — 文件列表页领域汇总卡:`arrivedToday`(created_at 今日)/ `pending`(RECEIVED)/ `processed`(LOADED)/ `failed`(FAILED),均取自 file_record 现有列
- `GET /api/console/queries/job-definitions`
- `GET /api/console/queries/outbox-retries`
- `GET /api/console/queries/outbox-deliveries`
- `GET /api/console/queries/file-pipelines`
- `GET /api/console/queries/file-pipeline-steps` — 步骤输入、输出摘要及错误消息在展示时遮蔽可识别的敏感字段和凭据形式
- `GET /api/console/queries/file-dispatches`
- `GET /api/console/queries/channel-receipts`
- `GET /api/console/queries/file-channels`
- `GET /api/console/queries/file-arrival-groups`
- `GET /api/console/queries/file-errors` — 错误消息遮蔽可识别的凭据形式；原始记录按文件模板配置的内容脱敏策略展示
- `GET /api/console/queries/file-templates`
- `GET /api/console/queries/instances` — 支持 `sortBy=duration`、`minDurationSeconds` 和精确作业编码 `exactJobCode`；精确条件优先于原有 `jobCode` 模糊条件，列表和计数均在分页前过滤。新前端依赖支持该参数的 Console：发布时须先更新并核验所有接收查询的 Console 实例，再加载新前端；旧 Console 忽略未知参数时只会按兼容传入的 `jobCode` 模糊匹配，不能视为精确查询。已打开页面跨版本以及混版过程尚需在目标环境验证。
- `GET /api/console/queries/instances/{id}`
- `GET /api/console/queries/instances/batch-status` — batch query instance status by `instanceNos[]`
- `GET /api/console/queries/job-step-instances`
- `GET /api/console/queries/job-step-instances/{id}`
- `GET /api/console/queries/partitions` — 按作业实例分页查询 `job_partition`（分区粒度；`job-step-instances` 是步骤粒度）
- `GET /api/console/queries/workflow-definitions`
- `GET /api/console/queries/workflow-nodes`
- `GET /api/console/queries/workflow-edges`
- `GET /api/console/queries/workflow-runs`
- `GET /api/console/queries/workflow-runs/{id}`
- `GET /api/console/queries/workflow-node-runs`
- `GET /api/console/queries/workflow-node-runs/{id}`
- `GET /api/console/queries/workflow-topology`
- `GET /api/console/queries/ai-audits`
- `GET /api/console/queries/dead-letters`
- `GET /api/console/queries/retries`
- `GET /api/console/queries/catch-up-approvals`
- `GET /api/console/queries/batch-days`
- `GET /api/console/queries/batch-days/{bizDate}/window`
- `GET /api/console/queries/workers`
- `GET /api/console/queries/file-channels/{channelCode}`
- `GET /api/console/queries/file-templates/{templateCode}`
- `GET /api/console/queries/files/{id}`
- `GET /api/console/queries/file-pipelines/{id}`
- `GET /api/console/queries/trace-snapshot` — 按租户和 `traceId` 聚合跨域排障快照；除原有领域列表外，`data.timeline` 提供按 `occurredAt` 排序的只读时间线项。
- Query endpoints must return typed list DTOs or documented view objects. Avoid raw entity lists and anonymous maps in new query APIs.
- `execution-logs` is a UI alias for `audits` and uses the same response shape.
- `channel-receipts` is a receipt-focused alias of `file-dispatches`; it uses the same request fields and response DTO, but gives the frontend a stable semantic entrypoint for receipt tracking.
- `workflow-topology` returns `ConsoleWorkflowTopologyResponse` with `workflowDefinition`, `nodes`, `edges`, `workflowRuns`, and `nodeRuns`; the frontend should use those five fields directly instead of reconstructing a generic object map.
- All paginated query endpoints accept `tenantId`, `pageNo`, and `pageSize`. In addition, the following endpoints support server-side filtering:

| Endpoint | Filter Parameters | Match |
|----------|-------------------|-------|
| `/query/audits` | `operationType`, `operationResult` (exact); `operatorId`, `traceId` (partial); `fileId` (exact); `startTime`/`endTime` (range) | mixed |
| `/query/alerts` | `severity`, `status`, `alertType` (exact); `traceId` (exact); `startDate`/`endDate` (range on `last_seen_at`) | mixed |
| `/query/files` | `fileStatus`, `bizType` (exact); `fileName` (partial); `traceId`, `fileId` (exact); `fromTime`/`toTime` (range) | mixed |
| `/query/instances` | `jobCode` (partial); `instanceStatus`, `instanceNo`, `bizDate` (exact); `traceId` (partial); `startDate`/`endDate` (range); `sortBy` (`id`/`duration`); `minDurationSeconds` (threshold filter) | mixed |
| `/query/job-definitions` | `jobCode`, `jobName`, `workerGroup`, `queueCode` (partial); `jobType`, `scheduleType`, `enabled` (exact) | mixed |
| `/query/job-step-instances` | `jobInstanceId`, `jobPartitionId`, `stepCode`, `stepStatus` (exact) | exact |
| `/query/partitions` | `jobInstanceId`, `partitionStatus` (exact) | exact |
| `/query/workflow-definitions` | `workflowCode` (partial) | partial |
| `/query/workflow-nodes` | `workflowDefinitionId` (exact); `workflowCode`, `nodeCode` (exact); `nodeType`, `enabled` (exact) | exact |
| `/query/workflow-edges` | `workflowDefinitionId` (exact); `workflowCode`, `fromNodeCode`, `toNodeCode`, `edgeType`, `enabled` (exact) | exact |
| `/query/workflow-runs` | `workflowDefinitionId`, `workflowCode`, `relatedJobInstanceId`, `runStatus`, `currentNodeCode`, `traceId` (exact) | exact；`workflowCode` 匹配该编码的所有定义版本，可与 `workflowDefinitionId` 组合 |
| `/query/workflow-node-runs` | `workflowRunId`, `nodeCode`, `nodeStatus` (exact) | exact |
| `/query/outbox-retries` | `retryStatus`, `eventKey` (exact) | exact |
| `/query/outbox-deliveries` | `deliveryStatus`, `eventType`, `eventKey` (exact) | exact |

工作流运行按编码筛选的配对部署应先升级 Console API，再升级 Console 前端。旧前端仍可按 `workflowDefinitionId` 请求新后端；若新前端连接会忽略未知 `workflowCode` 参数的旧后端，运行列表可能没有按编码筛选，不能将此混版结果视为准确筛选。相关混版部署尚需在目标环境验证。

`trace-snapshot.timeline` 是诊断投影，不是新的事实表，也不改变各领域状态机的写入责任。时间线项的 `message` 只允许摘要字段；前端应按 `source/eventType/status` 展示，不能把它当作可重放事件流。

### Streaming

- Streaming endpoints use `text/event-stream` and return raw SSE frames instead of the `CommonResponse` JSON envelope.
- The Console browser client calls `POST /api/console/auth/stream/ticket` with the session cookie and CSRF header, then opens `EventSource` with the returned `?ticket=<ticket>`. A ticket is valid for five minutes and can authenticate one connection. Reconnecting requires a fresh ticket.
- SSE GETs can also authenticate with a valid Console session cookie. Streaming POSTs such as `/api/console/ai/chat/stream` use the session cookie and CSRF header.
- The realtime stream currently emits `ready`, `heartbeat`, and domain event names such as `pipeline-definition-created`, `pipeline-definition-updated`, and `pipeline-definition-toggled`.

### Notification Subscription Management

- `GET /api/console/notifications/channels` — list notification channels
- `GET /api/console/notifications/channels/{channelCode}` — get channel detail
- `POST /api/console/notifications/channels` — create notification channel (EMAIL / DINGTALK / WECOM / WEBHOOK / SMS)
- `PUT /api/console/notifications/channels/{channelCode}` — update channel
- `DELETE /api/console/notifications/channels/{channelCode}` — delete channel
- `POST /api/console/notifications/channels/{channelCode}/test` — send a real test notification via the channel's sender (SSRF-guarded + timeout for WEBHOOK); returns the actual delivery outcome (`success`/`status`/`message`/`errorSummary`) and writes a `notification_delivery_log` row
- `GET /api/console/notifications/rules` — list subscription rules
- `GET /api/console/notifications/rules/{ruleId}` — get rule detail
- `POST /api/console/notifications/rules` — create subscription rule (links channel + event types + filters)
- `PUT /api/console/notifications/rules/{ruleId}` — update rule
- `DELETE /api/console/notifications/rules/{ruleId}` — delete rule
- `GET /api/console/notifications/delivery-logs` — list delivery logs (param: `tenantId`, `limit`)
- Channel and rule reads, plus delivery-log reads, allow all four console roles.
- Channel and rule create/update/delete, and real test sends, require `ROLE_ADMIN` or `ROLE_TENANT_ADMIN`.
- Database tables: `notification_channel`, `subscription_rule`, `notification_delivery_log` (V49 migration).

### Config Approval Flow

- `POST /api/console/config/releases/{releaseId}/submit-approval` — submit release for approval (changes status to PENDING_APPROVAL)
- `GET /api/console/config/releases/{releaseId}/approval` — get approval detail for a release
- `POST /api/console/config/approvals/{approvalId}/approve` — approve (changes release to PUBLISHED)
- `POST /api/console/config/approvals/{approvalId}/reject` — reject (changes release back to DRAFT)
- Submit, approve, and reject require `ROLE_ADMIN`.
- Approval detail view allows `ROLE_ADMIN`, `ROLE_AUDITOR`, and `ROLE_TENANT_ADMIN`.
- State machine: `DRAFT → PENDING_APPROVAL → PUBLISHED` (approve) or `DRAFT → PENDING_APPROVAL → DRAFT` (reject).
- Database table: `config_approval` (V49 migration). Enum `ConfigLifecycleStatus.PENDING_APPROVAL` added.

### 跨环境配置同步

- `POST /api/console/config/sync/export` 导出源租户/环境配置包，`POST /api/console/config/sync/preview` 只读预判，`POST /api/console/config/sync/import` 导入目标集合，均需要 `ROLE_ADMIN`。
- `ConfigSyncBundlePayload` 包含上述九类配置，采用完整集合读取，不包含可新建的Pipeline定义。
- 导入逐目标事务执行，目标收据与该目标配置同事务提交。审计使用 RUNNING、SUCCESS、PARTIAL_FAILED、FAILED；提交结果未知时保留RUNNING并按原身份核对，不直接推断失败。
- `GET /api/console/config/sync/logs` 通过 `tenantId`、`pageNo`、`pageSize` 分页查询；`GET /api/console/config/sync/requests/status` 以审计租户和原 `Idempotency-Key` 读取原审计，未找到不证明未执行。
- `POST /api/console/config/sync/logs/{logId}/reconcile` 只核对持久目标收据，不重新应用配置。原请求恢复与未知结果处置见[配置治理手册](../runbook/config-governance.md#配置同步响应丢失与原请求恢复)。
- 持久事实为 `config_sync_log` 与 `config_sync_target_receipt`；普通初始化与租户复制不能直接套用同步导入的收据恢复保证。租户复制的原请求回查适用上述[配置批操作契约](#配置批操作原请求回查)。

### Alert Routing / Notification Policy Status

- Alert routing Excel maintenance is available via the standard upload → preview → apply flow.
- Notification subscription management is now fully implemented (see above).

## Workflow Trigger API

- `POST /api/console/workflow-definitions/{id}/trigger`

Request headers:

```http
Idempotency-Key: tenant-a:workflow-daily-settlement:2026-03-21:req-001
X-Request-Id: req-001
X-Trace-Id: trace-001
Cookie: batch_console_token=<session-jwt>; XSRF-TOKEN=<csrf-token>
X-XSRF-TOKEN: <csrf-token>
```

Request body:

```json
{
  "tenantId": "tenant-a",
  "bizDate": "2026-03-21",
  "triggerType": "MANUAL",
  "payload": "{\"source\":\"console\"}"
}
```

The path ID selects the Workflow definition and the body carries its tenant, business date, trigger type, and payload. Job definition detail/list actions resolve the managed single-job Workflow ID before calling this endpoint. Dry-run planning uses the dedicated dry-run API.

## Compensate API

- `POST /api/console/jobs/compensate`

Request body:

```json
{
  "tenantId": "tenant-a",
  "jobCode": "daily-settlement",
  "bizDate": "2026-03-21",
  "targetInstanceNo": "INST-20260321-0001",
  "reason": "manual compensate"
}
```

## Rerun API

- `POST /api/console/jobs/rerun`

Request body:

```json
{
  "tenantId": "tenant-a",
  "jobCode": "daily-settlement",
  "bizDate": "2026-03-21",
  "targetInstanceNo": "INST-20260321-0001",
  "reason": "rerun failed partitions"
}
```

> **Governance / Tenant Self-Service / Archive & Cleanup Policies / Cluster Diagnostic / Self-Service Rerun · Compensation / Event Catalog**:these endpoints are already enumerated in the **Current Route Catalog** above (see the same-named subsections: Governance, Tenant Self-Service, Archive Policies, Cluster Diagnostic, Self-Service Jobs, Event Catalog). The `File Upload & Arrival Confirmation` endpoints (`presign-upload` / `{fileId}/content` / `{fileId}/confirm-arrival`) are listed under the **Files** subsection above (with `tenantId` / `channelCode` / `fileName` params and the `file` multipart form field).

### API Versioning

All console APIs support versioned paths via URL prefix:

- `/api/v1/console/**` → rewritten to `/api/console/**`
- `X-API-Version` response header indicates current version (`1`)
- `Accept-Version` request header is recognized for future negotiation

### Worker Warmup

- `POST /api/console/workers/{workerCode}/warmup` — trigger worker warmup (param: `tenantId`)

### Frontend Telemetry

- `POST /api/console/telemetry/events` — 批量接收前端遥测；数组必须有 1–50 个非空事件，空元素按参数错误返回 400。
- Request body structure:

```json
{
  "app": "batch-console",
  "userId": "admin",
  "sessionId": "sess-abc123",
  "events": [
    {
      "type": "error",
      "name": "TypeError: Cannot read property 'id' of undefined",
      "ts": "2026-04-10T12:00:00.000Z",
      "page": "/jobs",
      "props": { "stack": "at JobList.vue:42", "componentName": "JobList" }
    }
  ]
}
```

- `type`: event category — `route` / `click` / `api` / `error`
- `name`: event name or description
- `ts`: ISO 8601 timestamp string
- `props`：受键数、字节数、深度及数组长度限制的属性对象；只用于校验，不将原文写入遥测日志。
- Outer `app` / `userId` / `sessionId` provide session context without repeating per event
- Max 50 events per batch
- 服务端通过 slf4j 记录安全类型、名称长度、页面是否存在及属性键数，不写入调用方控制的事件正文、页面值或 props 原文；后续导出沿既有 OpenTelemetry 管道。
- `error` type events are logged at ERROR level; all others at INFO level
- Requires JWT authentication (any authenticated console user)
- Frontend should batch non-critical events (click, route) and report errors immediately
- See `docs/design/logging-architecture.md` for full logging pipeline design

## File Download API

- `GET /api/console/files/{fileId}/download`
- Query params: `tenantId` (required), `approvalId` (optional).
- Response is **raw file bytes** (`Content-Disposition: attachment`, MIME from metadata or `application/octet-stream`), **not** the `CommonResponse` JSON envelope.
- When the file’s template enforces download approval, `approvalId` must reference an **APPROVED** (or **EXECUTED**) approval; omit only when `batch.security.bypass-mode=true` or policy does not require approval.

## Error Code Baseline

- `INVALID_ARGUMENT`
- `VALIDATION_ERROR`
- `MISSING_IDEMPOTENCY_KEY`
- `NOT_FOUND`
- `CONFLICT`
- `STATE_CONFLICT`
- `UNAUTHORIZED`
- `FORBIDDEN`
- `BUSINESS_ERROR`
- `NOT_IMPLEMENTED`
- `SYSTEM_ERROR`
