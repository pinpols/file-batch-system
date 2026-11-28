# Workflow 活跃运行上限 Console 配置方案（2026-11-28）

状态为待实施。基线为后端 `main` 的 `dbc03ab14` 和前端 `main` 的 `e7124faf5`。沿用 [ADR-050](../architecture/adr/ADR-050-multiple-active-runs-per-biz-date.md) 及 V386 的定义级 `max_active_runs_per_biz_date`，整数范围 `1–64`，默认 `1`。相同租户、Workflow、业务日内 `CREATED` 和 `RUNNING` 占槽，正式与 dry-run 分别计数。

## 1. 配置契约

- 当前定义的列表和详情返回 `maxActiveRunsPerBizDate`。复用 Console 的管理员、租户管理员和租户归属校验，新增设置入口 `PATCH /api/console/workflow-definitions/{id}/active-run-limit`。请求提交目标整数，缺失、非整数、低于 `1` 或超过 `64` 走标准参数错误。变更记录操作者、租户、定义、旧值及新值。同值请求返回当前设置。
- 按运行配置管理。前端在 Workflow 定义操作区展示及编辑，提示作用范围和默认值，编辑权限沿用现有角色规则。新建后可直接编辑，初始值由数据库给定。画布保存、草稿发布和调度开关保持独立写入，历史定义版本、复制和配置包沿用既有行为。后端更新 OpenAPI 后重新生成前端类型，前端实现从独立工作树交付，避开当前导航改动。
- 升额成功后后续准入立即采用新值。降额时，如果任何业务日的任一运行模式仍有活跃槽号高于新上限，返回 `409` 及可重试原因，待相应运行退出活跃状态后可再次提交。活跃运行及其槽位保留。仅检查活跃数量覆盖不了槽位空洞，例如仅槽 `2` 活跃且槽 `1` 空闲时降到 `1`，原准入仍可能占用槽 `1`。

## 2. 准入与降额事务

1. 先在真实 PostgreSQL 上固定现有槽位空洞和两种事务先后顺序。逐个核对 `DefaultWorkflowRunLaunchService`、等待启动真正占槽时的调用、`WorkflowRunManagementApplicationService` 人工恢复及重复请求和可能的其它活跃状态写入口。等待任务筛选可保留现有方式，写 `CREATED` 或恢复至 `RUNNING` 并占槽前必须读取受保护的上限。
2. 首选以同租户定义行为同步边界。正常准入获取 `FOR SHARE` 后读取上限，持有锁到占槽事务结束，并行准入之间仍可共享此锁。Console 降额以 `READ COMMITTED` 事务获取同一行的 `FOR NO KEY UPDATE`，再用独立语句查高号活跃槽，更新与审计同事务提交。读取、加锁、核对及更新必须以租户和定义标识定位。现有 `REPEATABLE READ` 准入遇到配置行在快照后更新时，按 `40001` 重试完整事务。两侧先核对现有锁顺序，再确定加锁位置。[PostgreSQL 行锁](https://www.postgresql.org/docs/17/explicit-locking.html#LOCKING-ROWS) · [事务隔离](https://www.postgresql.org/docs/17/transaction-iso.html)
3. Orchestrator 当前对定义表没有 `UPDATE` 权限。PostgreSQL 行锁语句需要该表至少一列的 `UPDATE` 权限，优先评估仅负责锁定并返回 `(tenant_id, definition_id)` 对应上限的 `SECURITY DEFINER` 函数。函数使用固定安全 `search_path`、限定 schema 和受控 owner，撤销 `PUBLIC EXECUTE`，仅向 Orchestrator 运行角色授予执行权限。使用真实等价的受限角色验证函数访问、数据库租户边界和跨租户参数，定义表权限沿用现有基线。跨租户内部调度角色应按其声明的数据作用域验收。合入前以角色验证和锁性能结果确定实现。[PostgreSQL SELECT 权限](https://www.postgresql.org/docs/17/sql-select.html) · [安全定义函数](https://www.postgresql.org/docs/17/sql-createfunction.html#SQL-CREATEFUNCTION-SECURITY)

## 3. 交付与验收

| 批次 | 交付 | 合格条件 |
|---|---|---|
| W1 · 并发保护 | ✅ 已本地实施并完成真库验收（2026-11-28）：新增 `V390__workflow_definition_active_run_limit_lock.sql`（`SECURITY DEFINER` 函数 `batch.lock_workflow_active_run_limit`，仅授权 `orchestrator_role`），`DefaultWorkflowRunLaunchService` 与 `WorkflowRunManagementApplicationService` 全量占槽路径改为 `FOR SHARE` 加锁读取上限，`fresh-platform-schema-manifest.sha256` 已同步（`ROUTINE 54→55`）。 | `WorkflowActiveRunLimitConcurrencyIntegrationTest` 2/2、`PauseResumeStateMachineIntegrationTest` 4/4、`WorkflowRunPauseResumeTest`、`WorkflowRunManagementApplicationServiceTest` 通过；覆盖受限角色、跨租户返回空、未授权拒绝、槽位空洞与双事务两种提交顺序（`40001` 重试与降额检出高槽）。定向压测对照待独立负载环境补齐。 |
| W2 · Console API 与前端 | ✅ 前后端已本地实施并完成验收（2026-11-28）：后端列表/详情 DTO 新增 `maxActiveRunsPerBizDate`，新增 `PATCH /api/console/workflow-definitions/{id}/active-run-limit`（`WorkflowActiveRunLimitApplicationService`，`READ COMMITTED` + `FOR NO KEY UPDATE` + 槽位空洞检测 + 降额 `409` + 同事务 `console_operation_audit` + 缓存失效与实时事件），已同步 `docs/api/console-api.openapi.yaml` 与中英文错误翻译；配对前端已在独立工作树 `/private/tmp/bc-workflow-active-run-limit`（分支 `feature/workflow-active-run-limit`）重新生成 `src/types/api.generated.ts`，接入 `workflowApi.updateActiveRunLimit` 及 `WorkflowDefinitionList.vue` 展示/编辑弹窗与 `409` 冲突提示。 | 后端 `WorkflowActiveRunLimitIntegrationTest` 1/1、控制器单测 23/23 通过；前端 `gen:api:check`（in sync）、`typecheck`（0 错误）与 `workflow.test.ts` 通过。目标环境真实角色交互与 W3 滚动发布待合入后执行。 |
| W3 · 滚动发布 | 先部署数据库能力和运行角色授权，再升级全部可写 Orchestrator，最后开放 Console 写入口并发布前端。 | 混合 Orchestrator 版本期间保持写入口关闭；恢复旧 Orchestrator 前先关闭写入口并等待在途改额完成。通过目标环境确认运行角色、版本和滚动过程。 |

本方案采用降额冲突立即返回 `409`、字段首期仅作为当前运行配置的产品口径。实施完成后，更新 ADR-050 的实际配置入口说明、Console 操作说明、验证记录和 [待办状态](todo-master.md#2026-11-28三项后端整改)。
