# 渐进式发布与灰度策略（Progressive Delivery）

> 适用范围：`file-batch-system`（后端控制面、调度编排与五类 Worker）+ `batch-console`（前端）
>
> 配套文档：[版本发布流程](releasing.md) · [Compose CD 路线图](compose-cd-roadmap.md) · [上线前准备](go-live-readiness.md) · [部署脚本说明](../../scripts/deploy/README.md)

## 1. 为什么不能全系统套用随机比例金丝雀

本平台属于**多租户、强状态机、Kafka 异步消费 + Quartz 调度 + 共享 PostgreSQL/Flyway**的批处理系统：

1. **Kafka 消费不认 HTTP 百分比**：同一 Consumer Group 按分区均分消息，无法靠网关随机切 10% 流量控制后台批量任务灰度比例。
2. **PostgreSQL Schema 全集群共享**：新旧版本共库期间无法“按流量切库”，且镜像回滚不会撤销已应用的 Flyway 迁移。
3. **长分片与外部副作用**：Import/Export/Process/Dispatch/Atomic 作业可能持续数分钟并触发 SFTP/HTTP 回调或写入 `biz.*`，直接重启容器会打断在途任务。

因此平台采用 **分层混合发布策略**：按组件状态特征分别选择最安全的发布方式，并固化**固定升级顺序**与**不可变 Release Manifest**。

---

## 2. 分层发布矩阵

| 组件层 | 推荐策略 | 平台已有支撑能力 | 关键约束 |
|---|---|---|---|
| **PostgreSQL Schema（Flyway）** | **Expand-Contract（两阶段兼容迁移）** | `scripts/ci/check-migration-safety.sh`、`compose-release.sh migrate` | 禁止单次发布内破坏性删列/改类型；迁移先于应用执行；镜像回滚不回滚库结构 |
| **5 类 Worker**（`import`/`export`/`process`/`dispatch`/`atomic`） | **租户 / Worker Pool 金丝雀灰度** | `worker_pool_code`、`capability_tags`、租户专属 topic、`POST /api/workers/{workerCode}/drain`、`DRY_RUN` 模式 | 新版本先挂 `canary` 池承接试点租户，先跑 `DRY_RUN` 再跑真实业务日；下线前先 `drain` 排空在途分片 |
| **`batch-orchestrator` + `batch-trigger`** | **先迁库 + 短混版滚动升级** | `OrchestratorDrainController`（`/internal/orchestrator/drain`）、`DefaultWorkerRegistryService.rejectUnsupportedProtocolVersion` / `rejectOutdatedSdkVersion`、ShedLock | 不长期 50/50 蓝绿双活；升级期间保持 N/N-1 协议与 DB 兼容 |
| **`batch-console` 前端 + `batch-console-api`** | **蓝绿发布** 或 **按租户 Header/Cookie 金丝雀** | 静态资源 contenthash、Valkey 共享会话/限流/配置缓存、[`canary-routing.conf.example`](../../deploy/docker/nginx/canary-routing.conf.example) | 前端与 `console-api` 必须**成对路由**（防前端调到旧后端缺字段）；SSE 长连接需 `proxy_buffering off` 与优雅重连 |

---

## 3. 固定升级顺序与部署脚本编排

所有环境（Compose CD 与后续 Kubernetes）严格遵循同一升级顺序：

```text
Stage 0: 预检与优雅排空
  - 校验不可变 release-manifest.json（两仓 SHA + 9 服务 @sha256 digest）
  - 可选：调用 Orchestrator /internal/orchestrator/drain 暂停新受理并等待在途排空
Stage 1: 数据库 Expand 预迁移（可选独立执行）
  - compose-release.sh migrate <manifest> <env>（使用不可变 orchestrator 镜像一次性跑 Flyway）
Stage 2: 控制面编排层（orchestrator + trigger）
  - 先拉起并等待健康就绪，确保协议上限 >= 新 Worker
Stage 3: 执行层（worker-import / export / process / dispatch / atomic）
  - 拉起并等待全部 5 类 Worker 健康就绪
Stage 4: 控制台与前端（console-api + frontend）
  - 最后切换对外入口，执行全量容器 RepoDigests 与 HTTP 健康/版本校验
  - 任一阶段失败自动采集现场快照并回滚 previous.json
```

`scripts/deploy/compose-release.sh` 默认开启 `BATCH_RELEASE_STAGED_ROLLOUT=1` 自动按 Stage 2 → Stage 3 → Stage 4 顺序推进（如需兼容一次性全量 `up`，可显式传 `BATCH_RELEASE_STAGED_ROLLOUT=0`）。

---

## 4. Worker 试点租户金丝雀操作流程

1. **部署金丝雀 Worker**：启动 1 个新镜像 Worker，配置独立 `worker_pool_code`（如 `import-canary`）与 `resource_tag=canary`。
2. **绑定试点租户**：在 Console 中将内部试点租户（或非核心租户）的队列/作业路由至该池，其余租户流量完全隔离在旧版本池。
3. **两级验证**：
   - 先触发 `DRY_RUN` 验证配置解析、编排与下游连接，不产生业务副作用；
   - 再运行 1 个完整真实业务日，核对以下门槛：
     - 新增死信（`dead_letter_task`）= `0`
     - 分片失败/重试率无异常上升
     - `claim` / `report` P95 延迟与 Outbox 待投递积压在基线内
     - 产出文件校验和与外部回执 100% 对账
4. **全量放量**：通过 `compose-cd-production.yml` 晋级同一不可变 `release_id`（不重构建），按固定顺序完成全量滚动升级。

---

## 5. 前端与 Console API 按租户灰度（Nginx 网关模板）

参考 [`deploy/docker/nginx/canary-routing.conf.example`](../../deploy/docker/nginx/canary-routing.conf.example)：

- **匹配规则**：请求头 `X-Tenant-Id` 命中试点租户白名单，或携带 `batch_canary=1` Cookie 时，将**前端静态页面与 `/api/console/` 同时路由到 `canary` 组**，确保前后端契约一致；其余请求走 `stable` 组。
- **共享状态**：`stable` 与 `canary` 的 `console-api` 共享同一 Valkey（会话版本注册表、滑动窗口限流、配置失效广播），切流不丢登录态。
- **长连接**：`/api/console/ai/chat/stream` 与实时 SSE 端点强制 `proxy_buffering off`、`proxy_http_version 1.1` 与长 `proxy_read_timeout`。

---

## 6. N/N-1 混版与回滚边界

- **协议兼容**：
  - Kafka 事件（`batch.trigger.launch.v1`、`batch.task.dispatch.*`）与 Outbox JSON 遵循只增不删、忽略未知字段；
  - `DefaultWorkerRegistryService` 校验 `protocolVersion` 与租户 `worker.min_sdk_version`，拒绝不兼容 Worker 注册。
- **回滚入口与红线**：
  - 自动回滚：`compose-cd.yml` / `compose-cd-production.yml` 在部署或 smoke 失败时自动执行 `compose-release.sh rollback <env>`；
  - 人工应急回滚：通过 `.github/workflows/compose-cd-rollback.yml` 执行，必须输入确认短语 `ROLLBACK <env>` 并确认 **镜像回滚不撤销已执行的 Flyway 迁移与外部回调副作用**。
- **Phase 2（Kubernetes）演进**：进入多节点 K8s 后，将第 4 节观测门槛直接映射为 Argo Rollouts `AnalysisTemplate`，复用同一不可变 `release-manifest.json` 与 `release_manifest.py render-helm-values`。
