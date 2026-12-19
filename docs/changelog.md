# 工程基线规范条款变化日志

## 2026-12-19 前后端待办统一收口与历史归档

- 将散落在后端 `todo-master.md`（原 1,541 行）、`hardening-backlog.md` 及前端 `docs/backlog/`、近期审查报告中的未闭环事项统一收口至 [`docs/plans/todo-master.md`](plans/todo-master.md) 单一视图，按「近期专项待联验 / 发布前目标环境验收 / 隔离容量与外部接入 / P3 微调 / 条件暂缓与不做」五组集中维护。
- 将 2026-10 至 2026-12-17 全部已关闭批次与过程日志无损归档至 [`docs/archive/plans/todo-master-history-2026-12-19.md`](archive/plans/todo-master-history-2026-12-19.md)，同步更新历史锚点引用与配对前端 `docs/README.md`、`docs/backlog/` 引导口径。

## 2026-12-14 版本与启动留痕

- 应用运行包写入 `Implementation-Build-SHA`：`scripts/local/build-apps.sh` 注入当前 commit（脏树追加 `-dirty`），`deploy/docker/Dockerfile.app` 把 `BUILD_REVISION` 透传给 Maven；未注入时保持 `unknown`，不得作为版本证据。
- `batch-common` 在应用就绪后输出一行 `build identity app=... version=... commit=... pid=... host=...`，本地与容器日志均可直接核对运行版本。
- `scripts/local/report-runtime-state.py` 新增 `--record`，按月追加 `build/runtime-state/runtime-state-YYYY-MM.jsonl`，包含观测时间、源码、进程启动时间、JAR 摘要、本地 Compose 镜像 revision 和前端版本。
- `start-all.sh` / `restart.sh` / `stop-all.sh` 通过 `scripts/lib/local-build-identity.sh` 追加 `logs/current/app/lifecycle.jsonl` 启停历史（UTC 时间、模块、pid、JAR 摘要、源码 commit、脏标记）；`restart.sh --build` 同样注入构建 SHA。
- 前端本地构建与 dev server 默认从当前仓库读取 commit，dev 模式提供 `/version.json`；CI 仍以 `VITE_GIT_SHA` 为准。
- 差异覆盖率检查器自动豁免顶层 `record`、`entity` / `entities` 包和 JPA 实体等数据载体并输出豁免清单；装配配置类、监听器和普通业务类仍按变更行计算。测试口径见 [编码规约 §14.9](coding-conventions.md#149-数据载体的覆盖豁免)。
- 说明分别见 [本地开发](runbook/local-development.md)、[本地日志布局](runbook/local-log-layout.md) 与 [工程流程验证](runbook/engineering-flow-harness.md)。

## 2026-12-12 Console AI 诊断设计与实施边界

- 补充[诊断内部组件依赖图](plans/console-ai-diagnostic-harness-2026-12-12.md#诊断内部组件依赖图)，对齐目录、部署、时序和数据流向对默认禁用适配器、排序条件、证据引用与授权失效的说明。
- 用文本目录树展示 [Console AI 工程结构骨架图](plans/console-ai-diagnostic-harness-2026-12-12.md#console-ai-工程结构骨架图)，标明开发中的诊断编排、核心和排序适配器。
- 补充[Console AI 部署架构图](plans/console-ai-diagnostic-harness-2026-12-12.md#console-ai-部署架构)，标明同进程职责、可选模型调用与后续拆分位置。
- 记录[完整交付规模与部署复评](plans/console-ai-diagnostic-harness-2026-12-12.md#完整交付规模与部署复评)，分别估算已定范围和候选场景，明确独立构建与独立部署的触发条件。
- 明确[Console AI 产品定位与交互边界](architecture/adr/ADR-045-console-ai-ops-assistant.md#产品定位)，补充证据不足、重试、补跑请求与对象不可见时的[回答示例](plans/ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md#运维回答规范)。
- 更新[Console AI 设计导航](plans/ai-integration-plan-2026-07-10.md#console-ai-设计导航)与 ADR-045，明确首期范围、按需检索、整轮预算、诊断调用时序和试点停止条件及数据流向图。
- 补充[诊断数据、知识库与评测分工](plans/console-ai-diagnostic-harness-2026-12-12.md#诊断数据与知识评测)，用共享 Worker 回退的配对案例说明误判边界，同步 AI-H01、H02、H04 验收条件。
- 新增[诊断 Harness 与模块边界评估](plans/console-ai-diagnostic-harness-2026-12-12.md)，关联原接入、成本治理方案和 AI-H01 至 H05 待办。未变更运行时、授权与部署。
- 补充[多租户与安全设计 §11](design/multi-tenant-and-security.md#诊断数据流向)及 AI-SEC-01 至 12、AI-REL-01 至 03 待验清单，明确业务运行、诊断、分析和出数独立于模型。

## 2026-12-12 本地运行时 WARN 噪声收敛

- Worker Kafka 消费者显式设置 `connections.max.idle.ms`（≥30 分钟且不低于 `max.poll.interval.ms`），消除 coordinator 连接提前关闭告警。
- 本地运行时 WARN 策略登记 dispatch/notification SSRF、资产新鲜度扫描、弱 JWT、Workflow 校验与入站 scope 等仅 local profile 的预期告警；`LOCAL_ATOMIC_GUARD` 保持 ACTION_REQUIRED，不静默放行平台库 DataSource 风险。
- 清理本地 5 个陈旧 RUNNING Workflow 运行，避免 stuck reconciler 因无效执行快照持续重复告警。

## 2026-12-12 许可证门禁区分瞬态依赖解析失败

- `check-dependency-licenses.sh` 改走 `run-maven-with-resolution-retry.sh`，Maven Central 429/网络抖动按依赖解析失败重试；重试耗尽时明确提示“未进入许可证扫描、不视为许可证违规”，真实构建失败与红线许可证命中仍按原逻辑阻断。
- Maven 重试包装同时覆盖 `[FATAL]` 父 POM 解析失败，并新增 429 回归；许可证检查在 PR Gate 中使用 5 次重试、20s 起步退避和 300s 预算。
- 许可证/SBOM 合规、安全扫描、Flaky/变异测试、SDK transport、Console 增量覆盖与 Full Regression 的 Maven 调用统一改走同一重试包装，避免同类网络瞬态在各门禁重复误报。
## 2026-12-12 基础设施同协议切换加固（C2–C5）

- Kafka topic 预建：`scripts/data/init-kafka-topics.sh` 在 RF>1 或显式 `min.insync.replicas` 时探测 broker 数，RF 大于 broker 数退出 2，3 broker 低 RF/缺 min.insync 输出 WARN；新增 [Kafka 预建与排空切换](runbook/kafka-cluster-cutover.md)，覆盖自定义 worker 直连 topic 清单与回滚。
- 对象存储：新增 `public-endpoint`、`credentials-mode=default-chain`、生产建桶 WARN、启动探针 copy/getFrom、可选预签名可达性校验、预签名 TTL 7 天上限和批量删除逐键错误检查；配置说明见 [S3 后端接入](runbook/object-storage-s3-backends.md)。
- Redis：启动检查 `maxmemory-policy`，非 `noeviction` WARN、`CONFIG` 不可用 INFO，不阻断；运维基线见 [依赖运维](runbook/dependency-operations.md)。
- PG 只读副本：`ReplicaLagMonitor` 区分“无副本”与“不可观测”，不可观测时 gauge 为 -1 且不隔离副本；托管 PG 可设 `quarantine-on-no-streaming-replicas=false`，见 [读写分离](runbook/read-replica.md)。
- 配置治理登记与 `.env.example` 同步；本地定向测试与静态门禁结果见[方案 §17](plans/infra-client-port-consolidation-2026-12-12.md#17-c2c5-实施与本地验证2026-12-12)。

## 2026-12-12 Kafka 客户端配置与 WAIT 探测

- [ADR-028](architecture/adr/ADR-028-sensor-wait-node.md) 补充逐节点截止时间校验与 Kafka 物理主题授权。图校验和运行时按租户检查授权，迟到命中执行既定超时动作。
- [编码规约 §3.3](coding-conventions.md) 统一 Kafka 客户端公共属性与管理端装配。含凭据的配置按 SECRET 登记，部署和升级步骤见[部署手册](runbook/docker-deployment.md)。

## 2026-12-11 后端全量门禁

- 全量门禁和手动 Staging Gate 的 Maven 缓存键纳入镜像配置与预热步骤。冷缓存准备阶段打包五类 Worker，分片只接受精确缓存键，避免恢复测试在启动 Worker 前因离线依赖缺失失败。见 [CI 手册](runbook/ci.md)。
- Console B2 的配置缓存失效队列集成测试显式注入专用 PostgreSQL 数据源，并断言当前库身份，避免共享测试上下文写入的队列项影响租约与角色策略断言。

## 2026-12-09 Harness 对标实践落地

- 提交/推送钩子新增决策模式（`PRE_COMMIT_DECISION_ONLY` / `PRE_PUSH_DECISION_ONLY`），输出真实门禁 ID、决策与原因；`plan-change-precheck.py` 直接消费，不再维护第二套钩子条件，报告不再声明不存在的门禁。
- 新增 `check-shard-test-execution.py` 与 `shard-critical-tests.json`，在 PR 必需聚合 job 核对 Worker/Console 等关键测试的 Surefire 报告：缺报告、全跳过、零用例、错模块、失败或旧报告均阻断；`shard-test-exemptions.json` 登记 fuzz 标签和实库门控类。
- 新增 `check-guard-boundaries.py`，校验 Controller、Worker、Mapper、SDK 四个边界的治理守卫仍在登记且仍在 Java 治理执行范围。
- 业务验收新增双租户正常与越权、失租重领旧回报拒绝、业务日关闭后补跑三个场景，复用既有集成测试并逐类核对报告。

## 2026-12-09 工程流程 Harness

- 新增 `scripts/ci/report-project-structure.py`：递归发现 Maven reactor 与独立工具链，按 Git 跟踪文件映射模块/资产域，`--check` 检查未登记顶层路径、缺失 POM 和被跟踪的构建产物。
- 新增 `scripts/ci/plan-change-precheck.py`：复用统一变更分类，输出受影响模块、提交/推送/PR 门禁、生成物与原因；只读预览，不替代钩子。
- 新增 `scripts/ci/check-generated-contract-drift.py`：OpenAPI→前端生成类型、配置治理、LOC、可读性和 schema 资产漂移报告；前端缺失记为 `not_checked`。
- 新增 `scripts/local/report-runtime-state.py`：记录源码 SHA、运行 jar 摘要、进程实际打开的 JAR/manifest、前端 SHA/版本/进程、端口、健康/smoke 和旧包运行标记。
- 新增 `scripts/ci/report-pr-closure.py`：只读核对 PR head、仓库来源、精确 ref、本地/远端 tip、必需检查、合并 SHA、主干 Full CI 和分支/worktree 占用；tip 偏离或查询失败不给出清理候选。
- 新增 `scripts/local/run-business-acceptance.py`：固定失租恢复、重复回报、跨租户拒绝场景，按模块和执行标识归集 Surefire 报告，逐类验证实际运行用例。
- 后端 PR 的 API 漂移检查优先使用同名配对前端分支并固定到解析出的提交。PR 收尾对来源仓库和查询失败作明确校验。运行态报告以启动参数和打开文件的 inode 核对应用制品。
- OpenSSF Scorecard、Jazzer、季度依赖盘点和 Sonar 可通过仓库 Actions Variables 启停，默认运行。

## 2026-12-09 本地钩子与 CI 按需触发

- `pre-commit` 以 Git 索引为准：部分暂存 Java 明确失败并提示处置，Spotless 限定到暂存文件所属模块，删除与改名两侧参与分域，workflow 文件不再触发应用配置/开关检查，脚本自测按变更脚本与共享 helper 的消费者选择。
- `pre-push` 读取每条待推 ref 的实际 SHA 与远端基线，新分支使用共同祖先，多 ref 去重；检查器支持显式 `--head`/基线，不再固定当前 `HEAD`。
- PR `java-governance` 改由 `governance-required` 决定，聚合 job 对“应跑但 skipped”判失败；`static-java-quality` 仅由 Java/构建输入触发。
- 新增 `scripts/ci/tests/test_git_hooks.py` 覆盖待推 SHA、多 ref、真实基线与暂存快照；PR/Full 自测清单同步。
- 推送静态检查与 Mapper 守卫分别读取待推提交和暂存索引。每次在独立的临时 worktree 中执行并清理，支持 linked worktree 和并行推送检查。配置注解增删按待推树与基线识别。Spotless 直接限定暂存 Java 路径。
- PR Worker import/export/atomic 分片试用 Google Cloud Central 镜像。安装阶段对可恢复的 Maven 传输错误采用有预算的指数退避，耗尽时输出独立失败标记。镜像 settings 进入试点的 Maven 缓存键。
- 治理执行器与共享构建 Action 纳入 `governance` scope。脚本选测覆盖 Shell、非同名测试和保守回退。

## 2026-12-09 全仓代码规约整改

- Mapper 状态写入守卫按 Git 生产资源清单扫描 Mapper XML，展开跨模块 SQL 片段，覆盖动态 SET 和 UPSERT，保留固定业务谓词。
- Workflow 降额测试按 PostgreSQL 的锁阻塞条件推进，宽 DAG 测试验收首节点派发数量。15 个集成测试类提取 46 处具名 SQL。Console 审批统一引用领域状态枚举。
- 本地提交前、PR Gate 和 Full Gate 的测试代码约定增加拦截直接传入 JDBC 方法的多行 SQL 文本块。
- Java 治理测试从 Git 源码清单推导 Maven 模块，JDBC 门禁从仓内基类识别继承字段。Mapper 资源枚举用独立 Git 样例验证新模块、嵌套目录和改名资源。

## 2026-12-08 分布式调度整改三项落地

- 宽 DAG：V396 把 `batch.workflow_run.current_node_code` 与归档镜像同名列扩为 TEXT，启动时「全部首节点编码逗号拼接」不再受 128 字符限制；单节点编码仍受 `workflow_node` 原宽度约束。
- 回执轮询：V397/V398 增加下次可查时间、领取标识、领取到期与查询次数，并改为「按到期时间领取 + 有上限指数退避 + 领取租约」；未确认记录改期让出批次，迟到回执按领取标识 CAS。
- 容量统计：`load-tests/sql/p2-run-end-to-end-summary.sql` 增加未建根、拒绝、全量完成率、最老等待、样本覆盖率、截止窗口成功率与受理对账列；REJECTED/GIVE_UP/DUPLICATE 归为拒绝、FORWARD_FAILED 视为可恢复等待，旧 Job 入口保留未建实例行并识别演练终态，未配置截止时间时窗口结果为 NULL；容量脚本透传可选 `CAPACITY_WINDOW_DEADLINE`。
- 回执串单修复：异步 ACK/改期按「领取标识 + 外部请求号 + 投递代次」CAS，重发、补偿与失败都会重置轮询状态；ACK 与文件状态同事务，文件更新失败回滚后可在下一轮重领；单次调用超时夹在 1–120 秒，领取预算夹在「至少一次调用」与 150 秒锁余量之间，租约覆盖整批最坏耗时，停机释放未开始行；领取改为同事务「候选查询 + 按主键回写」两步，状态条件为常量以匹配部分索引，避免通用计划下外层全表扫描；成功计数在事务提交后累加。V398 索引与 `NULLS FIRST` 排序对齐；V397 不在结构迁移内回填历史行（空值立即可领）。

## 2026-12-04 API/Key 收口与门禁

- Console API 的 10 个历史 snake_case schema（血缘证据、通知渠道路由/投递日志/订阅规则、批量窗口、文件详情）统一为 camelCase，并同步 OpenAPI、配对前端生成类型与调用方。
- 新增 `check-api-field-naming.py`、`check-key-literals.py`，合并 Shell 可移植性检查为 `check-shell-portability.py`；Redis/MDC/Header/Map 字面量边界纳入门禁。
- 删除 5 份已清零基线并改为缺失即硬门禁；收紧 Java 抑制与破坏性操作预算；内部 OpenAPI 漂移从软门禁转为硬失败。

## 2026-12-04 前后端联合上线签收

- [联合上线验收清单](runbook/go-live-readiness.md)统一候选、目标环境业务证据、容量排空、恢复演练和灰度决策。staging 执行手册按同一清单记录结果，专用仿真与真实认证的环境分别留证。
- 从[上线审计清单](standards/go-live-audit-checklist.md)和现行运行手册移出旧部署选项、测试数量和历史容量结论。早期测试盘点见[原始快照](https://github.com/pinpols/file-batch-system/blob/34d818a76da950ec9dff611c5498434cd5801ebe/docs/runbook/go-live-readiness.md)，当时发现见[上线真实性审计](audit/go-live-realism-audit-2026-06-21.md)。

## 2026-12-04 待办入口统一

- 当前事项统一登记到[待办总表](plans/todo-master.md)。GitOps 接入状态归入 PLAT-GITOPS-1，运维手册保留接入要求并链接该条目。

## 2026-12-01 门禁范围路由与 E2E 制品传输

- `detect-change-scope.py` 增加 `workflow-only` 输出：全部改动都在 `.github/workflows/**` 时，
  PR 的 Java 编译/PMD/Spotless 与 CodeQL 分析跳过；workflow 语法、策略、供应链和 secret scan
  保持执行，混合改动与未知路径回退重检查。见[变更范围契约](runbook/change-scope-contract.md#输出域)。
- E2E 准备把同提交构建产物与可缓存第三方依赖拆成 artifact 与 actions/cache 两条通道，分片记录
  下载字节数与还原耗时，为进一步重排长分片提供实测依据。见[CI Runbook](runbook/ci.md)。

## 2026-12-01 本地预推送耗时

- 预推送 Java 阶段改用并行 reactor（`MAVEN_ARGS=-T 1C`）：本机实测治理测试 224 秒 → 155 秒（-31%），45 个治理测试类报告完整。
- 隔离 worktree 缓存从“仅同一提交”扩展为“编译输入未变即可复用”：新旧提交在 `*.java`、POM、Maven wrapper、`config/quality` 上无差异时复用 `target/` 并按增量运行；有 Java/POM 变化仍重建，避免陈旧 class 掩盖编译错误。
- 本地治理测试触发收窄到治理入口脚本本身；`pr-gate`/`full-ci-gate` 的接线改动由同一 PR 的在线 job 实际运行，本地不再重复 45 个治理类。新建 worktree 上不再执行无意义的 `clean`。
- 残余风险：若在线 workflow 被删掉治理步骤，本地钩子不会发现；该保护依赖在线 job 与评审。

## 2026-11-30 校验边界与错误响应

- [编码规约 §11.3](coding-conventions.md#113-校验边界与错误响应)明确 HTTP 请求、业务规则和启动配置的校验责任，并记录公共异常处理器的入参错误响应。

## 2026-11-30 E2E Worker 池隔离

- `WorkerReportLostAfterBusinessCommitE2eIT` 在目标池上线后，把同组其他 `ONLINE` 池标为 `OFFLINE` 再驱逐选择缓存。集成测试关闭心跳超时调度，强杀也不会注销注册；只驱逐缓存仍会读回空闲残留池，`DefaultWorkerSelector` 按负载优先把它钉成直达 topic。

## 2026-11-30 配置治理扫描范围

- 配置登记表生成与禁用依赖检查改用 Git 当前工作树文件清单，覆盖真实新增源码并排除预推送缓存副本。两项扫描范围回归接入现有门禁测试组。[配置治理检查](../scripts/ci/README.md#check-config-governancepy)

## 2026-11-29 配置审批发布引用

- V391 将配置审批绑定到同租户发布版本，拒绝悬空引用并保留已有审批历史。租户清理按审批、发布的顺序执行。见[数据库结构指南](design/database-schema-guide.md#35-outbox审计配置与平台服务)。

## 2026-11-28 CodeQL 告警处置

- PostgreSQL 配额状态的窗口计算与持久化分离，调度快照只查询和计算，后台对账与容量预约继续负责写入。告警判定和验证见[本轮安全告警处置](verifications/security-alert-remediation-2026-11-28.md)。

## 2026-11-28 E2E 派发路由稳定性

- `WorkerReportLostAfterBusinessCommitE2eIT` 在 Worker 上线后驱逐 `WorkerRegistryCache` 的 `(tenant, workerGroup)` 快照：共享测试上下文里被强杀的 Worker 在心跳超时前仍是 ONLINE，陈旧快照会让 launch 选中已死 Worker，把派发钉到 `base.node.<workerCode>` 直达 topic，本次启动的 Worker 永远收不到消息。
- 同一用例在发布后校验 `job_task.assigned_worker_code` 只指向本次 Worker 池（或未钉选），把路由前提失败提前为明确断言，而不是 120s 业务等待超时。

## 2026-11-28 控制流可读性门禁与 import 排序

- Spotless 增加 `importOrder`：静态导入在前，随后 `java/javax/org/com/lombok/io`；全仓一次性格式化，仅调整 import 顺序，不改语义。
- 新增增量门禁 `check-java-control-flow.py`：拦截 then 块已以 `return` / `throw` / `continue` / `break` 结束时仍写 `else`，以及 `application` / `domain` 业务层新增 `catch (Exception|Throwable)`；边界类按白名单豁免。
- 门禁已接入 PR gate、pre-push 和本地治理测试；只检查新增行，历史代码作为基线不动。
- 控制流规则与边界写入编码规约 §1.7、CI 手册和脚本索引。

## 2026-11-27 空值判断写法统一（阶段 9 Task 18）

- 对象引用判空改用原生 `x == null` / `x != null`；字符串空白与集合/Map/数组空判断继续统一到 `EmptyValues`，Stream 使用 `Objects::nonNull` / `Objects::isNull`。规则见[编码规约](coding-conventions.md#18-空值判断写法)。
- `check-empty-checks.py` 不再拦截原生对象判空，只拦截新增的零散 `.isEmpty()` / `.isBlank()` / 长度判断；门禁自测覆盖允许与拦截两条路径。
- 生产代码机械替换 3,716 处旧 `EmptyChecks.isNull/isNotNull` 调用、7 处方法引用和 399 处组合判空；迁移完成后移除 `isNull/isNotNull`，避免死 API。
- `EmptyChecks` 更名为 `EmptyValues`；单方法 `Texts.hasText` 合并为 `EmptyValues.hasText`，删除 `Texts`。
- `Guard` 更名为 `Preconditions`；SDK 独立副本更名为 `SdkEmptyValues`，补齐 `hasText`/`CharSequence` API 与 `@Contract`/`@Nullable`。
- 结构化多行字符串门禁改为按逻辑字符串内容比较，代码表达式或三元换行变化不再误报；补充允许与拦截回归用例。

## 2026-11-26 升级后验证与发布边界补强

- `run-tests.sh` 构建前先安装根 POM，避免 `-pl` 模式读取旧缓存父 POM 导致本地测试混用旧依赖管理。
- Java SDK 发布冒烟安装 core + starter，并在独立消费工程启动最小 Spring 上下文，校验 starter 自动装配与属性绑定；starter 仍未进入 Central 发布集合。
- 统一 starter README 的 Spring Boot 兼容口径；发布与滚动升级 runbook 增加 Ingress 入口和混合版本 staging 验收项。

## 2026-11-26 Java 格式化统一为 Palantir 120 列 / 4 空格

- Spotless 的 `palantirJavaFormat` 从 `GOOGLE` 兼容模式（实际 100 列 / 2 空格）切换为 `PALANTIR`（120 列 / 4 空格），与仓库文档、`.editorconfig` 及 Spring Boot / IntelliJ 主流约定一致。
- 全仓机械重排 4 673 个 Java 文件，仅格式化、无业务变更；`docs/coding-conventions.md` 与 README 同步说明，`.editorconfig` 的 `[*.java]` 补 `indent_size = 4`。
- 该提交必须独立于业务改动审查；如需回退，整文件集合按格式化提交回退即可。

## 2026-11-25 E2E 分片失败日志统一归档

- Full CI 与手动 Staging Gate 按分片归档测试诊断日志，归档规则与测试类和方法解耦。参见 [CI 手册](runbook/ci.md)。

## 2026-11-25 全量门禁恢复用例诊断

- Full CI 与手动 Staging Gate 在活动 Spark 恢复用例所在分片失败时保留 Shell 和 Spark 的 Worker 与 Kafka 消费组诊断。编排就绪门闩用例的故障注入限定到发起线程。

## 2026-11-25 E2E Maven 依赖准备

- Full CI 和手动 Staging Gate 共用一次 Maven 准备。分片使用同次运行的归档，准备失败计入主干归责。详见 [CI 手册](runbook/ci.md)。

## 2026-11-24 内部 API Key 运维 scope 条款

- [ADR-035](architecture/adr/ADR-035-tenant-self-hosted-worker-sdk.md) 补充内部 API Key 的 `worker.ops` scope：Worker 执行凭据（`worker.execute`）只用于注册、心跳、认领、回报与续租，强制下线、接管、排空/恢复、状态变更和任务取消改为要求 `worker.ops`；平台 `X-Internal-Secret` 通道与 `*` 通配存量 Key 保持原语义。
- 判定与验证范围见[后端安全与资源审查](audit/backend-security-resource-audit-2026-11-23.md)：本机单测、真实 PostgreSQL 用例与 SDK 各语言工具链通过；真实拆分账号、目标环境与压测验收待补。

## 2026-11-24 Spring Boot 4.2.0 与 Spring AI 2.1.0 升级

- 根 POM：Boot parent 4.1.2 → 4.2.0，Spring AI 2.0.2 → 2.1.0；移除旧于 Boot 管理版本的 netty/Jackson 2/3/Tomcat/Mockito 覆盖，`opentelemetry-instrumentation` 升到 2.34.0-alpha（API 1.68）。
- 迁移 OTel appender、`TextMapGetter`、Micrometer observation handler 的废弃 API；两处依赖同类共享数据顺序的测试改为自包含（JUnit 6 默认方法顺序变化）。
- 同步更新 README、agent 基线、运行时兼容约束、技术栈、许可证清单与 SBOM；本地验证覆盖全 reactor 编译、各模块单测、8 应用启动、Flyway 389、Redis/Kafka 与 36/36 覆盖主链。
- 真实 Anthropic 端点（Bearer/API 版本/流式/工具）与缓存 token 费率对账仍需外部凭据和供应商账单，未纳入本次本地验证。

## 2026-11-22 主干 CI 紧急合入例外

- 将主干 8 项必需检查移入独立的 `Main CI required checks` 规则集，仅仓库拥有者 `pinpols` 可在 PR 合入时手动使用例外。主干写入保护与评审要求由 `main protection` 继续执行。操作与验证见 [CI Runbook](runbook/ci.md#开源多人协作策略)。

## 2026-11-22 业务表类型 SQL 覆盖补充

- 导出分页补充可变表 `updated_at` 同值跨页与 RANGE 分区表跨分区用例：单列游标明确失败，复合游标逐键一次。
- Process 增加 `biz.incremental_event` 增量业务 SQL 用例，覆盖 IN=42 只处理 43、空批不产生 OUT、下一轮 43 处理 44。
- `scripts/db/business/README.md` 补齐系统示例业务表清单；`worker-plugins.md` 说明 `updated_at` 与分区表的分页要求。
- 验证：`ExportKeysetRangeIT` 14/14、`SqlTransformComputePluginIntegrationTest` 21/21。

## 2026-11-22 后端整改 PR4 验收补强

- 增量水位改为热表与归档表各取数值最大的有效成功 OUT：较晚完成的较低 OUT 不再回退后续 IN；新增乱序完成与跨归档最大值真库用例。
- 新增准入上限 1 的等待恢复、Kafka ACK 与 DB 回写交错的 Outbox 用例，以及端到端汇总 SQL 的真实 PostgreSQL 自动化用例。
- 新增[三层整改完成度审计](audit/three-layer-remediation-completion-audit-2026-11-22.md)，区分本地已收口与仍需目标环境验证的事项。
- 仍待目标环境：12/6 同构建压测、JDBC 往返实测、双 Pod 取证下载与混版旧发布器退出顺序。

## 2026-11-22 后端架构整改实施

- 导出恢复：`DelimitedExportFormat` / `FixedWidthExportFormat` 区分首跑空输入与断点续跑；续跑首页为空且无列声明时返回 `EXPORT_GENERATE_RESUME_LAYOUT_UNKNOWN`，保留位点与残文件，不再用旧文件登记零行成功。
- Workflow 补槽：`WorkflowLaunchWaitReconciler` 改为认领后逐项提交、返回本轮 future；`WorkflowLaunchWaitResumeTrigger` 不再在恢复池线程等待子任务，整轮结束（含空批、异常、拒绝提交）后清除租户标记。
- 等待准入：`WorkflowLaunchWaitMapper.claimDue` 按 `1..max_active_runs_per_biz_date` 的实际空槽领取，与新 launch 使用同一容量规则。
- 人工恢复：新增 `WorkflowRunMapper.resumeIntoFreeSlot`，`PAUSED` 运行在同一事务内取得同组空槽；满槽返回 `error.workflow.resume_capacity_full`，唯一索引冲突在保存点内有限重试。
- 派发 Outbox：`markPublishingBatch` 返回 `(id, publish_attempt)` 凭据，成功/失败/放弃回写都校验该凭据，旧发布者不能再覆盖新一轮结果。
- 告警 Outbox：`V389` 增加 `claim_token`；超时复位复核扫描凭据、状态和超时条件，发布结果同样校验凭据。
- SDK 幂等：TypeScript、Go、Rust 的有时限存储在取得执行权时返回持有者凭据，写结果和释放原子校验；旧四方法自定义存储保留兼容路径。
- 取证包：Helm 增加 `orchestrator.forensic.persistence`，把同一 RWX 持久卷挂到所有 Orchestrator；生产 values 已启用，双 Pod 下载与重建后下载待目标环境实测。
- 文档校准：系统职责将 Outbox + Kafka 改为“至少一次投递”并写明两端责任；ADR-050 修正归档 `active_slot` 不能还原历史槽号；ADR-022 补充多副本共享卷设计。

## 2026-11-22 全后端架构审核

- 增加[模块覆盖与新增发现](audit/backend-architecture-review-2026-11-22.md)和[逐文件清单](audit/backend-source-inventory-2026-11-22.csv)。导出恢复、SDK 幂等、备用告警通知和取证包下载的整改入口已加入[待办索引](plans/todo-master.md)。
- [整改方案](plans/backend-architecture-remediation-2026-11-22.md) 汇总两轮审核事项，列明依赖关系、兼容性与关闭条件。

## 2026-11-22 Worker 分页与增量水位条款

- [worker-plugins.md](architecture/worker-plugins.md) 导出 GENERATE 明确分页唯一性要求：单列游标只接受可证明唯一的列，排序值可重复时必须配置唯一后缀（`detailTiebreakerColumn` / `cursorTiebreakerColumn`）；同值跨页与排序键 NULL 一律以配置错误阻断，不再产出静默缺行的文件。
- [system-flow-overview.md](architecture/system-flow-overview.md) §7.8.3 / §7.9.6 补启动水位取值口径：空批成功不产生 OUT，下一轮沿用最近一次有效水位；成功实例移入归档后仍可追溯；历史重放与补跑不推进正式增量水位。

## 2026-11-22 容量复核三项前置修正

- 端到端汇总改按根请求关联 `workflow_run` 计算完成数与 p95，子 Job 和直接 Job 入口单独计数；根请求存在但无运行/无完成样本时输出 `INVALID`。[容量复核](audit/backend-capacity-analysis-2026-11-22.md)记录实施与证据。
- 子 Job 启动返回后只核验节点绑定，已绑定同实例不再执行同值 UPDATE；保留未绑定补绑、冲突和租户校验。
- 根运行准入事务内复用一份节点与边，校验、START 路由和冻结快照不再重复读取；单测与隔离 PostgreSQL 验证完成，压测收益待下一轮 A/B。

## 2026-11-22 后端容量复核

- [容量复核](audit/backend-capacity-analysis-2026-11-22.md)补充根请求统计、子 Job 绑定与图定义读取的证据及对照条件，并链接到已有容量待办。

## 2026-11-21 后端待办整理

- [待办总表](plans/todo-master.md#后端执行顺序)按上线依赖、隔离容量复测和工程维护给出后端推进顺序。同步已合入的容量、栅栏和 Trigger 过载状态，并补入当前 Full CI 的文件到达匹配证据。

## 2026-11-21 后端调度与投递恢复架构审核

- [审核记录](audit/backend-architecture-review-2026-11-21.md)保存补槽线程阻塞、多槽位等待与人工恢复、派发事件超时回写的定向反例，并将整改入口加入[待办索引](plans/todo-master.md)。

## 2026-11-21 Workflow 多槽位准入和 launch 计时复核

- 更新 [ADR-050](architecture/adr/ADR-050-multiple-active-runs-per-biz-date.md) 的多槽位准入实现和满槽复查条件。[容量记录](verifications/load-test-local-2026-11-15.md#2026-11-21-workflow-多槽位准入优化)补充隔离 PostgreSQL 对照，并修正子 Job 派发子阶段重复计时。

## 2026-11-21 容量画像业务键基数默认值

- `load-tests/scripts/run-p2-capacity-profile.sh` 的 `CAPACITY_BIZ_DATE_CARDINALITY` 默认从 1 改为 100：基数=1 时所有运行共用同一 `result_version` 业务键，`ResultVersionWriter.lockBusinessKey` 的 `pg_advisory_xact_lock` 会串行化完成路径，吞吐被低估。基数=1 保留为热点键画像，脚本在 ≥1,000 请求时告警。
- [压测记录](verifications/load-test-local-2026-11-15.md#2026-11-21-业务键基数校准补充)补充基数 1 vs 100 对照（8.96 vs 15.74 任务/s）与 `pg_stat_statements` 证据；[待办表](plans/todo-master.md) BF-20261120-01 按此修正，不再把 24/12 的 5.0 run/s 归因于 Worker claim 容量。

## 2026-11-18 同一业务日多个活跃 Workflow 运行（ADR-050）

- 新增 [ADR-050](architecture/adr/ADR-050-multiple-active-runs-per-biz-date.md)：`workflow_definition.max_active_runs_per_biz_date`（1..64，默认 1）控制同一租户、Workflow、业务日与执行模式的活跃根运行数；用 `workflow_run.active_slot` + 部分唯一索引替代原先“一天一个活跃 run”的唯一索引，超出上限仍进入 `workflow_launch_wait`。
- [核心模型](architecture/core-model.md) 与容量 runbook 同步该不变量；默认 1 时行为不变，Console/前端尚未暴露该字段。

## 2026-11-14 Mermaid 制图检查表

- 新增 [Mermaid 制图检查表](../.agents/skills/documentation-governance/references/mermaid-diagram-style.md)，作为图审查与批量美化批次的执行入口；颜色、形状与语义仍以[架构导航图例](architecture/README.md#图例)和[文档治理](standards/document-governance.md) §9 为准。
- [图审查计划](plans/diagram-review-remediation-plan-2026-11-13.md)和当前待办已链接该检查表；未新增顶层 Skill。

## 2026-11-14 P3 文档图按图例统一

- 完成 P3 的 61 张实际需处理图（计划内 58 + 计划外 3）：按图例统一角色与结果颜色，时序图补 `autonumber` 与角色分组，决策树保留判断菱形、只给结论着色，并对必要图调整横向布局。B8 的 6 张 ER/类图和 B10 的 16 张 ADR/阶段计划按约定不着色或保留原貌。
- 修改文件内 95 个 Mermaid 块在 neutral/dark 共 190 次渲染 0 失败；统一文档站 `docs:build`（含 `docs:size`）通过，文档结构、日期和引用检查通过。逐图进程见[图审查与修改计划](plans/diagram-review-remediation-plan-2026-11-13.md#进度)。

## 2026-11-14 P2 文档图按图例统一并核对状态机

- 分区、outbox_event、trigger_request 三张状态图按源码重画为 stateDiagram：分区去掉不存在的 `RUNNING → CANCELLED`，补租约回收与人工重开；trigger_request 的 `PROCESSING` 更正为 Workflow 容量等待。[系统流程总览](architecture/system-flow-overview.md) §5 的 job_instance 聚合改为链接[状态机汇总](design/status-state-machines.md#31-jobinstance-状态机)。
- 端到端时序分组编号，§4.4 三张小图合并，Compose 两节点图改为连接语义，细高图改横向；进度见[图审查与修改计划](plans/diagram-review-remediation-plan-2026-11-13.md#进度)。

## 2026-11-14 SDK SQL 原子执行器按方言切分

- [ADR-036](architecture/adr/ADR-036-sdk-task-handler-templates.md) SqlAtomicHandler 一节补充：Java SDK 先取连接，再按数据库产品选择切分规则（MySQL / MariaDB 用 MySQL 规则，其余用 PostgreSQL 规则）；空 SQL 与超上限改为取得连接后拒绝。[SDK 对等矩阵](sdk/sdk-parity-matrix.md)同步记录 Java 与 Python 的方言差异。

## 2026-11-14 README 技术栈与 Worker 阶段表补齐

- README 中英文技术栈补齐主要层次：缓存/协调（Valkey 8 + Spring Data Redis、ShedLock、Caffeine）、安全（Spring Security + OAuth2/OIDC）、容错（Resilience4j）、可观测性（Micrometer/Prometheus、OpenTelemetry → Tempo/Loki、Grafana）、多语言 SDK、前端控制台、测试与构建部署；Spring Boot 补丁版本与根 POM 对齐为 4.1.2（文档此前停留在 4.1.1 / 4.1.0）。
- 五类 Worker 表改为阶段链列；dispatch 按 `DispatchStage` 顺序展开为 `PREPARE → DISPATCH → ACK → RETRY → COMPENSATE → COMPLETE`，并注明 `RETRY` / `COMPENSATE` 为失败分支步骤；atomic 的 `shell` / `sql` / `storedproc` / `http` 执行器与 allowlist / timeout / RCE 边界移到表下说明。
- [智能体基线](agent-baseline.md) §4 固定技术栈的 Spring Boot 版本同步为 4.1.2。

## 2026-11-14 job_instance 状态机按源码重画

- [状态机汇总](design/status-state-machines.md#31-jobinstance-状态机) §3.1 改为 stateDiagram 并逐条注明写入方：取消只来自 CREATED/WAITING/READY，终止与暂停只来自 RUNNING，超时落 FAILED，失败终态在全部分区成功后可修正为 SUCCESS；READY 当前无写入路径。疑似暂停被在途回报撤销已登记待办。

## 2026-11-14 图例入规范与首批 P1 图

- [文档治理](standards/document-governance.md) §9 规定着色与形状统一采用[架构导航图例](architecture/README.md#图例)，图例未定义的语义不着色；图例补充双向虚线表示一方发起的请求与响应。
- README 中英文总体架构图改为「控制面 → 可靠派发 → 执行面」横向读序；[Compose CD 路线](runbook/compose-cd-roadmap.md) §12 的 K8s 目标架构拆为运行拓扑与交付观测两张图。节点与连线语义不变，计划进度见[图审查与修改计划](plans/diagram-review-remediation-plan-2026-11-13.md#进度)。

## 2026-11-13 架构导航图视觉统一

- 架构导航所列的 17 张核心图统一为按角色着色、按层分组：模块结构、核心模型与四类状态路径、安全边界、回报丢失恢复时序、本地 Compose、目标发布拓扑，以及系统流程总览中的主链、观测和 DAG 编排。颜色只表示角色或状态，填充半透明以适配明暗主题；[架构导航](architecture/README.md#图例)新增图例。
- 节点、连线语义与图示内容不变；主链、核心模型和发布拓扑改为横向或按子图排布，减少交叉线和标题遮挡。DAG 编排图把 Workflow 与 Job 层之间的往返两条边合并为一条双向边。

## 2026-11-12 分支、数据结构与设计模式整改

- 按[分支、数据结构与设计模式审查](audit/branching-data-structure-pattern-review-2026-11-12.md)整改：配置包「填写顺序」sheet 的说明改为按 sheet 登记的描述表，补齐作业/工作流监控策略 sheet 的说明；Orchestrator 配置缓存 5 份读穿流程合并为一处；条件表达式的引号扫描、DAG 节点状态判定、Mermaid 渲染和推送标题改为枚举口径。
- 导出格式 XML 的生成后缀与对外文件名统一为 `.xml`。Java、Python SDK 的原子 SQL 切分与平台一致，PG dollar-quote 体内的 `;` 不再拆开语句；Java SDK 存储过程补齐与平台一致的标量 OUT 类型。审批推送中 `SELF_SERVICE` 类型显示字典标签「自助补救」。
- 删除没有子类的 `AbstractSingleSheetExcelService`（单元格解析函数移到 `SingleSheetExcelCellParsers`）和 `AuditableEntity`。

## 2026-11-12 Java 可读性阶段 9 门面删除记录

- ADR-008 补记后续：`DefaultTaskExecutionService` 门面只剩纯转发，已随 `TaskExecutionService` 接口一并删除，调用方直接注入对应子服务（控制器入口只用 `TaskAssignmentService`）。事务边界原本在子服务上，未变化；属于内部重构，对外 API 与发布配置不变。详见 [Java 可读性阶段 9 计划](plans/java-readability-phase-9-plan-2026-11-11.md)。

## 2026-11-10 Workflow 槽位等待与结算竞态测试稳定性

- `JobNodeDispatchIntegrationTest#capacityWaitRecoveryRacingSettlement_shouldKeepBatchDayInFlight` 在围栏释放后用 Awaitility 等待 `RESUMED` / 单恢复 RootRun `RUNNING` / 业务日 `IN_FLIGHT`。生产 `WorkflowLaunchWaitReconciler` 的 5s 扫描可能先于显式 `reconcileTenant` 认领等待并阻塞在结算围栏上，显式 Future 会提前返回；根运行的独立事务先提交，`RESUMED` 仍未可见。main full gate run 42804543630 因此读到 `WAITING`。断言口径与围栏同步不变，不改变生产逻辑。
- `AtomicTaskPipelineE2eIT#shouldNotRepeatHttpSideEffect_whenCompletedAtomicRetryMessageIsRedelivered` 在给已运行的 `TaskDispatchExecutor` spy 打桩前停止原子任务监听，打桩完成后再启动。消费线程并发调用同一 spy 时，Mockito 打桩会抛 `UnfinishedStubbing`。full gate run 42811907158 的 E2E 2 因此失败。探针断言口径不变，不改变生产逻辑。
- Java SDK `TaskDispatcher.awaitClaimDecision` 在认领决定已经完成时返回该决定。执行线程若在调用方读到结果前因 `Error` 把调度器标成 fatal，旧循环会丢掉已写入的 `SUBMITTED` 并返回 `WITHHOLD`。full gate run 42815701093 的 `LeaseRenewalSchedulerTest#shouldStopRenewingTask_whenHandlerThrowsError` 因此失败。尚未完成的决定在 fatal 或停机时仍返回 `WITHHOLD`。

## 2026-11-10 Java 控制流可读性

- 后续按[控制流可读性审查](audit/control-flow-readability-2026-11-10.md)的候选实施：抽取 SQL 函数采集、租户复制影响分析、作业复制映射、模板草稿和账号工作簿解析等内聚职责，整理调度、回放、Worker 及 Console 的主流程；事务、短路、参数求值和异常边界保持原顺序。验证结果以审查记录的本次实施记录为准。
- 可读性路线图增加阶段 8：按业务阶段拆分控制流，保持异常翻译边界、阶段字符串和短路顺序；`if` / `catch` 数量不作为指标。
- 当前批次已在工作区落地：`FileArrivalSensorPolicy.probe`，以及 `ImportIngressScanner` 的分页、清理、索引写入和登记提交。原有单测通过。
- 2026-11-10 复核生产 Java 3100 个：同一语句两个三元运算符 16 处，其中并列缺省 3 处保留，同一行嵌套选择 13 处；另有 1 处跨行嵌套。合计 14 处。批次 1–4 已全部按原短路落地。批次 2–4 的 9 个原有测试类合计 88 项失败数为 0。嵌套 `if`、复合条件、`try/catch`、行数和 Map 数量不另开清零批次。审查记录见 [控制流可读性审查](audit/control-flow-readability-2026-11-10.md)。
- 同日封装审查覆盖阶段 8 改过的类，并按私有方法个数扫了后端生产 Java：不少于 15 个的有 69 个。个数不是拆类门槛。主类已经能顺着读的流程留在主类；叠在流程下面的另一块职责才考虑同包辅助类。本轮不拆。规则写入 `coding-conventions.md` §4.1.1。
- 同日按四类封装再扫这 3100 个生产文件：一句且只用一次的私有方法 111 个，多数是命名谓词、声明式登记或响应映射。纯转调已收回调用点。`GenerateStep.execute`、工作流重放提交和补偿提交按原顺序拆成阶段，创建运行的三处快照选择收成 `preferLaunchSnapshot`。扫描器登记簇未搬走。定向单测失败数为 0。
- `coding-conventions.md` 增加 §1.7，把守卫返回、嵌套三元、失败翻译边界和调度器三层 catch 的保留规则收进长期规范。

## 2026-11-10 文件等待、清单及回报发件箱边界

- 当前待办索引按源码复核：关闭已落地的批量开关准入、移动端渠道目的地和自助服务自批；补跑排除改为已合入、待真实联调。文件等待保留一项开放缺陷：无法映射来源类型的渠道，其历史回退会匹配全部历史文件。
- 系统设计与容量核查按用户选择以本地结果收口；将完整容量、恢复及目标环境缺项登记到当前待办，并保留原始证据与验收边界。
- 明确 Workflow 容量等待的优先顺序适用于等待记录，新请求可能先占用空闲槽位并延长已有等待。
- 说明 Go 和 TypeScript Kafka 适配器在未确认消息后有界等待并重读的行为，以及 Go 会暂缓整个消费者的边界。
- 说明 TypeScript Kafka 消费组重新分配时，旧分配的提交屏障会被清除，新分配从 broker 提交位置恢复。
- 明确 Workflow 汇合放行后仍可能受到队列和 Kafka 分区顺序影响，下游启动不保证即时。

- 说明控制面压测 PostgreSQL 压力采样的缺失记录和不完整状态。
- 说明控制面压测积压采样失败的报告、退出码和现场保留行为。
- 明确控制面混合画像按各启用模块分别检查 launch 写入 p95，说明本机反例验证入口及其范围。
- 补充 Atomic HTTP 执行器与作业两层重试叠加时的外呼次数示例及配置提示。
- 明确 Workflow 未指定时区时，完成截止监控使用平台默认业务时区，并要求触发与编排服务配置一致。
- 修正端到端定长导入夹具的解析字段与记录长度，并增加带 BOM 对象的双分片实际写入对账。
- 补充 Process 基准和长稳监控的 Kafka 采样目标与未知分区说明，避免将采样不完整误判为零积压。
- 校正 Process 流程说明：按当前 generation 隔离暂存，JSONB 发布与清理同事务，失败旧代回收受独立删除开关与实例围栏约束。
- 更新 ADR-028 的文件占位、具体渠道匹配、历史记录兼容和 WAIT 不可达分支推进说明；更新 ADR-040 的权威清单绑定、分页扫描与持久状态边界，目标环境验证限制保留在对应记录。
- 明确回报 Outbox 关闭开关修复后的升级检查与排空步骤，说明旧版本可能留下记录且仅修复代码不会触发后端切换守卫；具体操作见[有状态后端切换手册](runbook/stateful-backend-cutover.md#4-worker-report-outbox)。

## 2026-11-08 Workflow 槽位等待恢复测试稳定性

- `JobNodeDispatchIntegrationTest#systemCapacityWaitRecovery_shouldResumeEachRunnableTenantIndependently` 改为用 Awaitility 等待最终 `RESUMED` / `LAUNCHED` / 单 RootRun 契约：生产 `WorkflowLaunchWaitReconciler` 同时被 5s `@Scheduled` 调度且 `claimDue` 使用 `for update skip locked`，显式扫描可能跳过已被后台认领的等待项，原即时断言在 #1337 的 main full gate 上偶发读到 `WAITING`（同 commit 重跑通过）。修复不改变生产逻辑与断言口径。

## 2026-11-08 CodeQL CSRF 读路径告警收口

- 修复 CodeQL `java/csrf-unprotected-request-type`（alert #1461）：`GET /api/console/config/sync/requests/status` 的只读查询经 `auditTransaction` 的 `Supplier` 回调，CodeQL 虚拟分发到全仓 `Supplier` 实现后误判该 GET 可触达写库。改为在服务方法上声明 `@Transactional(propagation = REQUIRES_NEW)` 并直接执行 mapper 查询，保持原独立事务、租户绑定与只读语义不变，移除泛型回调后调用图不再触达写库。

## 2026-11-08 P1-A E2E 回归修复

- 修复 P1-A Stage 1 迁移引入的 E2E 回归：`E2eConsoleImportApplication` 与 `RuntimeConfigImportDispatchE2eIT.ConsoleConfig` 的 `@MapperScan` 仍按旧包白名单声明，漏扫新增的 `console.domain.config.mapper`，导致 7 个 E2E shard 的 ApplicationContext 因 `ConfigCacheInvalidationOutboxMapper` 找不到而启动失败；改为与生产一致的 `console.domain.**.mapper`，并移除已清空的 `console.service` / `console.web` 组件扫描。
- 新增 `E2eConsoleMapperScanGuardArchTest`，校验 console mapper 包均位于 `console.domain.<ctx>.mapper` 且被端到端控制台应用的 `@MapperScan` 覆盖，避免同类漏扫再次只在 Full CI 现形。
- 修复 `triggerRestart_resumesBoundedTwoDayCoverageBeforeBatchDaySettlement`：批次日改用生产 `CalendarBizDateResolver` 解析（cutoff 之前的触发归前一业务日），不再用 fireTime 的 UTC 日期，避免结算阻塞断言随执行时刻误判为 SETTLED。
- 验证：受影响 E2E 类（`WorkflowOccurrenceCatchUpApprovalE2eIT` 36、`DeadLetterApprovalReplayE2eIT` 5、`RuntimeConfigImportDispatchE2eIT` 1、`WorkerProcessRestartRecoveryE2eIT` 2）本地真实 Testcontainers 运行通过；新守护测试通过。

## 2026-11-08 P1-A Stage 1 包结构收尾

- `batch-console-api` 清空顶层 `web` / `mapper` / `service` 与 `domain.entity|param|query|command` 旧包：62 个生产文件与 2 个 SecretVersion 契约按既有边界归入 `domain.<ctx>`；新增 `config` 为第 10 个有界上下文。
- `BoundedContextDependencyArchTest` 纳入 `config` 并新增旧包守卫；豁免机制从 SOURCE 级 `@SuppressWarnings` 改为运行时 `shared.arch.BoundedContextExemption`（唯一豁免为 `ConsoleQueryController` 跨上下文只读聚合）。
- 19 个 Controller/Service 测试同步到对应 `domain.<ctx>.web|service`；`@MapperScan` 移除旧 `console.mapper` 包。
- 验证：console-api 全量测试、ArchUnit 守护、OpenAPI 路由一致性与 `git diff --check` 通过；`application` / `infrastructure` / `support` 顶层包的进一步上下文化不在本次范围。
- 修复 IDE 报告的 `DefaultTaskOutcomeService` 中 `Timer.record` 在 Micrometer 多 `Supplier` 重载下的歧义（改为块 lambda 明确 `Runnable`）；修复归档架构文档中指向未入库文档的失效链接。

## 2026-11-05 批量认领服务端配置退役

- ADR-046 服务端配置行更新：批量 claim/report 端点始终可用，仅由 `maxBatchSize` 限制单次请求；从未参与准入的服务端 `batch.task.batch-claim.enabled` / `job-overrides` 已退役（DOC-BATCH-FLAG-1），是否批量由 Worker 侧 `batch.worker.batch-claim.enabled` 决定。

## 2026-11-03 三租户覆盖验收入口固化

- 新增独立 `coverage-harness.sh`，统一覆盖包运行配置、初始化、全类型执行和可选触发矩阵；已有租户受控复用，默认前后限定清理 `*_COV_*` 运行产物，不执行 reset、清库、删卷或共享数据清理。
- 以 `scripts/lib/coverage-config.py` 统一 IMPORT/EXPORT 模板、渠道和主机信任配置，避免在命令或临时接口补丁中重复维护。
- `acceptance-validation` 增加 harness 使用入口，明确静态导入、真实执行、业务副作用与恢复证据分层。
- CATCH_UP 场景改为注册 Trigger 前预置 CUTOFF 业务日与拒绝 occurrence，补跑结果记录 runId；Skill 明确该准备不证明 Quartz 自身拒绝记录路径。
- `todo-master.md` 增加前后端全部开放事项统一索引，逐项链接两仓权威计划、验收矩阵和原始证据（含前端界面验收、批量开户、AI/维护降级、Workflow、OIDC 与发布验收），前端 README 只链接此处；不再以历史“待办”字样代替当前状态。


- 移除三个已关闭一次性 PR 专用的 Full CI 派发工作流；常规 main Full CI 与手动入口保留。
- 每日 Sim 和 strict 按最近实际验证成功的提交检测未验证变更；失败、无基线或基线不在当前历史时重新验证。

## 2026-11-02 架构图与运行边界校准

- 校准模块依赖、执行职责、观测与扩缩条件；区分本地 Compose 配置示意和目标发布图，补充恢复时序、租户信任边界和分层状态说明。密集架构图按职责拆分，并统一直线／折线风格；架构索引补充文档站图示导航。
- 补充 ATOMIC 独立任务执行与未知结果处理的典型路径图，并明确 PROCESS、ATOMIC 在整体流程中的阅读入口。
- 调整实例层级、运行字段、Workflow 状态、安全边界、运营支线与死信旁路图的布局；校准死信重放受理与实际执行结果的区别。

## 2026-11-02 Workflow 文本长度契约门禁

- OpenAPI 破坏性变更守卫精确登记 Workflow 创建和完整更新的节点名称及边条件长度收紧；请求原始值超过限制（包括超限尾随空格）会被拒绝，旧调用方须先适配。其他字段、端点和长度仍由正反例验证阻断。

## 2026-11-01 配置回执与实际触发记录保留边界

- 按当前决定明确配置批操作登记与回执暂保留至相关租户清理，记录跨租户级联、原键回查限制与数据最小化；未设自动过期、归档或未来合规期限。
- 补充缓存失效队列确认删除与失败重试、实际触发观察的手动清理和未归档边界，不以队列清空或空观察推断全链路完成。

## 2026-11-01 四角色权限文档校准

- ADR-032 补充现行权限事实入口：独立资源队列和批次窗口管理限平台管理员，历史租户管理员下放表述保留为历史决策；当前行为以角色矩阵和 Controller 为准。

## 2026-11-01 依赖治理与测试汇总修复

- Renovate 配置关闭本仓自动更新；Dependabot 自动修复 PR 保持关闭，依赖告警与人工集中升级继续执行。
- PR、Full 和 Staging 测试汇总读取实际 artifact 名称，兼容单个 artifact 直接解压到根目录，同时保留成功作业缺报告阻断。
- Quartz misfire 恢复 E2E 允许后台对账在重启后先行处理 occurrence，仍核对最终请求唯一性与业务结果。
- SDK Kafka 测试改为等待消费者分区分配，替代固定睡眠。PR 将 JobNodeDispatch、CompensationFailureRecovery 和 BatchDayWaitingLaunchReference 集成类移至较短的编排恢复片；Full 将 20 个 E2E 分片收敛至 19 个、Staging 保持 19 个，两个 E2E 矩阵均限制最多 16 个并发；两者均将 Push 进程恢复与启动崩溃恢复分开，并按方法平衡 Workflow 补跑测试；实际 CI 墙钟时间待验证。
- 导入到导出与派发 E2E 使用尚未到截止时间的业务日，避免真实结算任务在跨作业链路期间关闭固定历史业务日。 派发主链测试类的夹具、请求和文件记录也保持同一未截止业务日。 人工跳过测试的两个场景同步夹具与请求日期。 Atomic 主链、混合、严格校验和负载测试也统一了业务日。 导入主链保留各场景相对日期并避免固定日期到期。 Outbox 恢复用例的夹具与请求日期保持一致。 导出主链、内容校验、分片与存储故障用例同步业务日与会计期间。 PROCESS 成功和失败场景同步业务日、种子数据、查询条件及插件水位；导入、导出和派发的失败路径同步夹具与请求业务日。终态通知的启动、重跑和载荷断言统一业务日，租户隔离与文件系统链路同步启动夹具和结算样本，进程推送、通知恢复、崩溃重启、触发器异步启动、重放受理、去重并发、旧报告围栏与 Worker 排空场景同步启动业务日。监控 Mapper 测试改为比较数据库中实际业务日，避免跨午夜断言漂移。
- E2E 上游安装预热 Spring Boot 打包插件，避免恢复用例离线构建 Worker 时遇到全新 Maven 缓存缺少插件依赖。

## 2026-11-01 跨月 schema 清单与 Maven 否定缓存

- 平台 Flyway 新鲜库清单按会话当前月把滚动月分区名和边界改写成相对偏移后再哈希，避免 V172、V173、V216 的固定窗口在跨月后改变 COLUMN、CONSTRAINT、INDEX、PARTITION、RELATION、TRIGGER 摘要。
- 上游 Maven 安装重试前只删除没有 jar/pom 的 `*.lastUpdated` 否定缓存。目标、幂等性和恢复方式已写入 `docs/runbook/high-risk-operations.md`，并只登记该脚本 1 项 filesystem-remove。

## 2026-10-31 并发恢复与 Full CI 剩余用例稳定化

- 并发依赖释放恢复：父节点校验发现已绑定同一 TriggerRequest 的 JobInstance 时按重复请求幂等短路，不再把请求覆盖为 REJECTED；新增单测覆盖同请求实例短路与其它请求实例仍拒绝两条路径。
- ReportInvocationFence 集成测试：共享全量库和 worker 选择缓存会保留同租户历史 ONLINE worker，用例改用专属 workerGroup，使派单只能命中本用例 seed worker，避免 claim 永久 READY。
- catch-up 审批 E2E：把 TriggerRequest=`LAUNCHED` 纳入同一有界等待，避免在异步启动链完成前读到 `PROCESSING` 中间态。
- 恢复锚点 Kafka offset 集成测试：拉长后台恢复扫描轮询间隔，避免 park 后的锚点立即被真实 launch 回收成 REJECTED，保持“稍后恢复”的 PENDING 断言确定。
- 回退 #1274 误加到 `shouldConvergeCoverage_whenConfigurationAndSettlementRace` 的结算业务日变更：该变更让预置 `nextFire` occurrence 落入查询业务日，`selectCountSql` 恒返回 1 造成确定性失败；bounded-coverage 用例的 CUTOFF/SETTLED 偶发仍需单独定位，本次不改其业务日。
- WorkerReportLost DISPATCH 恢复 E2E：launch 前隔离同租户其它 DISPATCH worker 并等待 Kafka 消费组 STABLE，避免 Full CI 共享库下 outbox 定向 topic 派给历史 worker、当前子进程永远收不到派发。

## 2026-10-31 测试汇总与 Flyway 门禁

- Full CI 剩余时序测试稳定化：JobNodeDispatch 的 schedule 次数断言改为至少两次（后台 waiting-partition 重评估属合法追加）；Sensor 重启的 deadline 探测等待 30s→90s；bounded-coverage E2E 的结算业务日改到次日，避免首批 coverage 上限恰好覆盖完整首日导致 CUTOFF/SETTLED 竞态。

- Full CI E2E 稳定性：WorkerReportLost 系列在派发前显式等待独立 Worker 的 Kafka 消费组完成分区分配，避免消费者入组前消息按 latest 跳过导致整段等待超时；并放宽报告等待窗口以适配低配 CI。

- 编排测试的 MyBatis SQL 使用日志级别控制，减少 CI 日志截断；需要时可启用 Mapper 调试输出。

- PR 的 Trigger 与 Worker 测试分片并行执行并合并覆盖率；Full CI 拆分编排长类与业务提交恢复长尾，合并覆盖数据并保留原有测试与必需检查。

- 拆分耗时 PR 测试并合并覆盖率，汇总 Java、E2E 和多语言 SDK 测试结果；缺失报告与跳过明确区分。
- 编排恢复/并发集成测试稳定化：批次边界断言期间关闭后台 @Scheduled 派发，只由用例显式触发批次；认领等待窗口延长并在超时时输出任务状态诊断，消除共享上下文调度与慢 CI 造成的偶发失败。
- Full CI 剩余 flaky 集成/E2E 测试稳定化：重试计划去重键唯一化；Quartz 重启清理先解绑 trigger 再删 job；重复派发场景的 claim 次数断言改为至少 N 次，保留副作用幂等精确断言。
- 恢复/并发集成测试与 catch-up E2E 再稳定化：全量共享库中隔离 seed worker，避免历史 ONLINE worker 被调度选中导致 claim 永久 READY；misfire 自动恢复与断言竞争时容忍 PENDING→REQUESTED，重启持久化断言仅在 PENDING 时校验。
- WDI 合并后移除存量 Flyway SQL 漂移的临时例外，恢复连续增量迁移检查。
- Rust 自托管示例使用认领返回的实际参数，保留结构化值。

## 2026-10-30 Flyway 连续性与临时例外

- Flyway 版本缺号改为阻断，并以连续、缺号和重复版本正反例守护。
- 修正迁移危险 SQL 扫描范围，纯注释改动的历史迁移不再与新增迁移一起误扫。
- 本仓 `fix/wdi-current` PR 临时放开已有迁移有效 SQL 漂移阻断，仅限新建空库；合并后移除例外，其他分支及 merge queue 保持严格检查。

## 2026-10-30 Workflow 节点名称校验

- 创建与全量保存 Workflow 时，缺少数据库必填的节点名称会返回参数错误；OpenAPI 和前端生成类型同步标记必填。
- 配置初始化创建或覆盖 Workflow 时，正式执行和演练都按逐项结果拒绝缺失节点名称，保留跳过现有项的语义。

## 2026-10-30 Import 到达事件扫描状态

- 扫描总开关关闭时，到达事件返回未触发及 `scanner-disabled`，保留通知计数，不计入即时扫描调用数。

## 2026-10-30 Import 位点完成后恢复

- 同步 ADR、阶段规划和位点模型说明，标明文件指纹及已完成位点的字段语义。

- 修正 LOAD 已完成位点恢复时的成功数，并在文件状态更新成功后清理暂存文件。
- 正式 LOAD 拒绝丢失、异常空文件及校验数量不匹配的暂存文件；续跑位点绑定文件 SHA-256，避免按旧行号跳过变更后的数据。
- LOAD 插件须确认整个输入分块；返回数不一致时失败并保留位点和暂存文件，防止未写入记录被跳过。

## 2026-10-30 业务库结构快照说明

- 明确 Import Worker 的业务库结构快照目前没有接入 Console 目标列校验，快照失败时可能保留旧数据。

## 2026-10-29 Outbox 运维补救入口

- 桌面和移动重试日志按重试状态识别耗尽记录，实际能否重投仍由事件当前状态决定。
- 移动端重投使用实际 Outbox 事件 ID 和服务端重置结果，切换租户时防止旧列表和旧回执误导操作。
- 清理与重投入口依据后端支持的事件状态启用；切换租户时清除旧诊断数据，确认期间租户变化则取消操作。
- 重投按服务端实际重置数量提示；合法 64 位事件 ID 按原始精度发送，拒绝越界或已失去精度的输入，避免操作到错误事件。

## 2026-10-29 Kafka 积压诊断

- 消费组查询失败或结果缺失时显示错误或数据不可用，避免误报零积压。
- Kafka 诊断异常响应及缓存回读时净化常见凭据，列表查询失败日志不再输出完整异常。

## 2026-10-29 Worker 可用性诊断

- 运维诊断在没有在线 Worker 但仍有运行实例时显示异常，保持与后端健康判定一致。

## 2026-10-29 运维诊断摘要

- Outbox 统计按接口发布状态与计数字段汇总，分别显示待发/发送中及失败/放弃，避免错误显示零积压。

## 2026-10-29 调度锁诊断计数

- 集群诊断按数据库 UTC 时间区分活跃和过期的 JDBC ShedLock 租约，不再把所有历史锁行计为活跃。

## 2026-10-29 文件束文件身份精度

- 文件束文件 ID 不再截断小数或溢出数值，也不接受可能已被 JSON 解析器舍入的浮点表示。

## 2026-10-29 文件束分区绑定来源

- 启动参数不能伪造文件束文件或目标渠道；任务载荷只从实际分区绑定生成束字段。

## 2026-10-29 Dispatch 渠道参数一致性

- Dispatch Worker 与调度侧使用相同的渠道字段优先级，确保已准入任务读取正确目标；文件束分区目标继续优先。

## 2026-10-29 文件束分发配置快照

- 文件束分发创建实例时按现有 Dispatch 快照规则捕获目标渠道配置和密钥版本，修复该类型未进入快照流程的问题。
- 文件束实际目标渠道缺失时拒绝创建不完整快照，渠道识别与分区清单一致，不再递归误取业务元数据。
- 普通分发部分渠道可捕获时保留已有渠道快照，避免其他识别结果缺失导致已有目标回退最新配置。
- 普通分发明确指定的目标渠道不存在时拒绝创建实例，避免后来创建渠道后读取未冻结的配置。
- 普通分发有明确目标时，不让业务元数据中无关渠道的缺失密钥阻断该目标；实际使用未绑定凭据的渠道仍失败关闭。

## 2026-10-28 SFTP 重命名连接异常结果分类

- SFTP 重命名回复发生传输异常时标记外部结果不明，避免把可能已完成的远端发布当作确定失败重试。

## 2026-10-28 SFTP 发布与主机密钥保护

- SFTP 安全重命名失败时保留已有目标；严格主机校验使用原始主机名及对应端口的 known_hosts 标识。

## 2026-10-28 硬超时扫描与回收竞态

- 硬超时终结在实例锁内复核运行中任务，避免扫描后租约回收已完成却仍按旧快照终止实例。

## 2026-10-28 作业硬超时执行起点

- 作业硬超时从首次真实执行入口计时，避免长时间排队后刚开始执行即被误判超时；缺少入口时间不作推断。

## 2026-10-28 重试扫描终态优先

- 修复暂停作业关联的 Workflow 已终态时重试被永久跳过的问题，保持消费端终态优先的收口语义。

## 2026-10-28 暂停任务的到期重试扫描

- 到期重试调度跳过暂停的作业及关联暂停 Workflow，避免暂停项占满扫描批次；普通重试查询保留原口径。

## 2026-10-28 嵌套事务补偿失败记录

- 补偿参与调用方事务时，在外层回滚并释放锁后记录失败；处理 handler 失败和外层后续回滚，避免自锁与命令遗留运行中。

## 2026-10-28 补偿命令超时对账互斥

- 执行中的补偿命令在业务事务持锁，对账跳过活跃命令；终态写入要求原状态仍为 RUNNING，避免并发对账后状态复活。

## 2026-10-28 Atomic HTTP 显式期望状态

- 明确配置且匹配的 HTTP 5xx 作为成功结果，不再错误重试；未配置期望状态时保留原重试策略。

## 2026-10-28 Atomic HTTP 期望状态重试

- 修复显式配置期望状态时幂等 HTTP 请求遇到 5xx 未重试的问题，失败结果继续只返回原有错误码。

## 2026-10-28 Worker 演练模式来源

- 派发时以作业实例的演练状态覆盖任务载荷中的同名业务参数，避免正式任务误按演练执行。

## 2026-10-28 导入演练文件副作用保护

- 导入演练不创建或更新正式文件记录，坏记录只留在演练上下文，不持久化正式错误记录或输出错误文件；Worker 失败回写不改变演练关联的正式文件状态。

## 2026-10-28 导出演练 SQL 模板保护

- SQL 模板导出在演练生成阶段明确返回不可用，避免查询规划执行函数产生业务数据库副作用；正式导出保持原行为。

## 2026-10-28 L3 SQL 计划探测安全边界

- L3 SQL 参数仅做静态检查；数据库 EXPLAIN 因规划阶段可能产生副作用而停用，合法 SQL 返回 `EXEC_SQL_PLAN_UNAVAILABLE`，不再报告计划通过。

## 2026-10-28 智能体实现原则

- 在协作说明中补充按真实边界校验、避免假设性防御和无收益抽象、维护生成物来源及测试真实行为的原则。

## 2026-10-28 正式与演练分片扫描顺序

- 新增 V365 扫描阶段与 V366 复合索引，记录跨批次优先级、回退和查询计划验证。

## 2026-10-28 调度公平分老化边界

- 消除极端配置导致的老化加分溢出，并使非正步长回退与配置说明一致。

## 2026-10-28 等待分片扫描周期

- 新增 V364 周期上界，记录持续新增、共享水位和迁移升级验证。

## 2026-10-28 等待分片共享扫描水位

- 新增 V363 共享扫描水位和版本条件更新，记录切换及并发验证。

## 2026-10-28 等待分片扫描轮转

- 等待派发按 ID 在批次间轮转并回绕，记录跨租户饥饿及暂停恢复的定向验证。

## 2026-10-28 Workflow 暂停期间等待派发

- 等待分片释放时锁定并复核所属 Workflow 状态，记录暂停、恢复及并发提交验证。

## 2026-10-28 普通节点汇聚规则

- 对齐普通节点的汇聚参数校验、运行语义和前端反馈，并保留合法默认配置。

## 2026-10-28 网关汇聚模式

- 对齐分支网关保存、前端校验和启动图校验的汇聚模式约束。

## 2026-10-28 Workflow 汇聚阈值

- 统一 N_OF 汇聚阈值的精确解析和校验，记录保存与运行验证。

## 2026-10-28 Kafka 等待数值校验

- 精确校验传感器分区和偏移，阻止溢出截断与负数误命中，并记录真实 Kafka 证据。

## 2026-10-28 错误消息语言回退

- 在共享配置关闭系统语言回退，验证 Console 中英文查询并保留应用覆盖能力。

## 2026-10-28 等待传感器错误参数

- 在传感结果边界净化错误参数，保留稳定错误键并记录验证范围。

## 2026-10-28 文件到达规则

- 修复文件到达模式中的 SQL 通配符误匹配，明确字面字符语义并记录数据库验证。

## 2026-10-28 作业关联文件查询容量

- 按关联 ID 收窄文件总数查询，保留原列表分页路径，并记录合成计划与目标环境限制。

## 2026-10-28 关联文件错误状态与时间边界

- 区分文件查询失败与空结果，说明归档范围，并补充夏令时自然日边界验证。

## 2026-10-28 作业关联文件

- 修复作业文件筛选和切换作业时的请求竞态，记录关联范围与验证边界。

## 2026-10-28 文件日期筛选

- 修复文件业务日期筛选和今日到达口径，记录跨层契约与验证范围。

## 2026-10-28 出箱重试事件类型

- 从完整租户与事件身份读取出箱事件类型，贯通筛选、计数及分页并记录验证范围。

## 2026-10-28 出箱投递主题筛选

- 将目标主题筛选贯通请求、列表和计数，记录真实数据库分页、字面匹配及长度验证。

## 2026-10-28 出箱投递错误脱敏

- 保护新投递记录及历史错误回查，保留本地化参数结构与普通错误，并记录验证和历史数据边界。

## 2026-10-28 补跑审批列表分页

- 按请求分页后关联最新审批并增量增加索引，记录数据库、HTTP、Flyway 和本地查询计划证据。


## 2026-10-28 审批详情固定 Map 治理

- 审批查询行直接映射至具名响应，记录字段、空值、时间和控制器回归证据。


## 2026-10-28 作业分区和 Workflow 节点游标排序

- 修复两条查询的游标首屏排序，记录真实数据库漏数反例、普通分页与租户隔离验证，补齐接口契约。


## 2026-10-28 告警和重试游标排序

- 两条游标查询首页与后续页统一排序，记录真实数据库漏数反例、普通分页和租户控制及剩余候选。


## 2026-10-28 操作审计游标排序

- 修复游标首屏与后续排序不一致，记录真实数据库反例、冷热与租户边界，以及其他查询的待核查候选。


## 2026-10-28 Console 游标整数边界与 Common Map 复核

- 非整数或越界数值游标不再截断或溢出，记录首红、HTTP与合法边界验证；复核 Common 动态 Map 所有权并保留实际扩展契约。


## 2026-10-28 业务日历时区校验

- 日历维护、初始化预演/应用和配置包行解析统一校验实际时区；保留省略默认值和跳过已有项语义，记录验证与目标环境缺口。


## 2026-10-27 订阅规则候选容量复核

- 合成数据比较全候选与保守预筛选，记录候选量、执行计划和目标环境缺口；保留通配符、大小写与自定义事件匹配。


## 2026-10-27 订阅规则候选筛选

- 修复数据库预筛选漏掉通配符和小写事件，保留应用精确匹配与租户、启用条件；记录验证及候选集容量待测项。


## 2026-10-27 订阅规则清洗后校验

- 对创建和更新规则的名称、事件类型在清洗后校验非空；记录四个首红和通过案例、受影响测试及契约同步。


## 2026-10-27 通知投递参数必填约束

- 对投递日志参数7个数据库必填字段在构造边界校验，保留可空字段；记录8项负例先红后绿、8项受影响验证及其余参数候选，不改历史归档。


## 2026-10-27 文件配置旧投影清理

- 按实际调用方退役文件渠道/模板旧Map投影及专属辅助方法；保留具名视图、脱敏和Excel/复制边界，记录方法对照与新增定向单测，不改历史归档。


## 2026-10-27 通知投递日志入参治理

- 三条投递审计调用改为具名Mapper入参，保留原JSON、异常及脱敏语义；记录真实PG和单测共14项证据，以及投影和构造校验缺口，不改历史归档。


## 2026-10-27 订阅规则入参治理

- 订阅规则创建和更新改用具名Mapper入参，保持租户、渠道、事件类型与启用语义；记录3项受影响测试及余项，不改历史归档。


## 2026-10-27 通知渠道入参治理

- 渠道创建与更新改为具名Mapper入参，保持活动冲突保护、软删除恢复及掩码配置语义；记录10项受影响验证、剩余候选与构造校验缺口，不改历史归档。


## 2026-10-27 投递日志无调用方入口清理

- 退役无调用方的通知投递日志状态更新接口和SQL，保留现有插入与热冷查询；按实际调用、XML对照和定向租户写入守卫记录证据，更新剩余Map候选。


## 2026-10-27 配置同步审计入参治理

- 配置同步审计创建/结果写入改具名Mapper入参，保留生成主键、租户与状态保护、JSON合并及事务顺序；17项受影响验证通过。更新25包台账与剩余候选，并保留参数对象必填构造校验的后续复核，不改历史归档。


## 2026-10-27 通知渠道创建完整性修复

- 更新通知职责边界、配置手册、OpenAPI及治理和待办总表记录：规范化后的编码统一查重和写入，创建只可恢复软删除渠道，活动冲突返回409。记录别名/受控并发真实HTTP首红与8个不同定向用例成功证据，区分6个通知与2个配置同步Map剩余入口；配对生成及类型检查同步，不重复无关成功项或改归档正文。


## 2026-10-27 日历说明修复与固定入参治理

- 更新25工作包台账、待办总表及配置手册：日历HTTP保存保留既有说明，5个具名参数及3个无调用方入口退役分别记录缺陷与规约证据。12个不同定向用例分段成功，首次11项通过后只修正并重跑夹具失败的1项；记录原SQL/字段/日期语义、证据复用及未验边界，归档正文不改。


## 2026-10-27 审查证据合并与定向复核

- 三份当日前后端审查/验证记录合为一份报告，迁移章节和跨仓引用后删除原文件，不以归档副本保留；历史首红、命令及边界继续可查。记录原14项风险片段源码核查与3项新变化，未修改业务代码或新增运行通过结论。


## 2026-10-27 审查范围收缩

- 当前待办改为已有Bug修复、直接影响及必要验证六项清单；停止全工程逐文件执行方式，保留原覆盖台账、历史失败与验证证据。配对前端及后端日期报告指向同一清单；本次只修改文档，代码审查仍暂停。

## 2026-10-27 后端定位与产物验收Bug续审

- 原审查/验证续记资源大小写切换、Redis生效配置漏读和致命失败被可空错误码软化三项，扩展13号语言根因到对象存储/Quota守卫；保留独立首红、真实PG拒绝与真实Redis配额证据。同步有状态切换手册、配置读取事实来源与ADR-030；不把局部运行结果写作全工程或发布验收。

## 2026-10-27 回报队列身份与领取Bug续审

- 原任务续记两种存储的执行报告覆盖、旧领取迟到确认/失败风险及指标修复；同步ADR-015、结构指南、Outbox职责和Worker运维手册。V360限定全新数据库停旧启新，SQLite不升级旧队列；保留真实PG/SQLite首红、后端语言首红、全模块397项和全新迁移4项、快照三类别变化与环境未验边界。

## 2026-10-27 Worker生命周期Bug续审

- 原审查/验证记录续记强停Future与迟到心跳两项确认问题，保留四个首红场景和Worker Core370项、上游环境跳过的真实范围；维护现有滚动升级手册、部署模型与接口注释，未扩大重试、业务重放或停机成功结论。

## 2026-10-27 作业包与向导Bug续审

- 原任务续记FE-BUG-43至47及组件/路由首红和回归；同步现有管理员作业包契约、普通作业入口区别、异步响应归属及关联/步骤语义。前端原用户指南与角色矩阵更新，原逐文件清单保持内容摘要与部分审查边界。

## 2026-10-27 配置复制与Workflow身份续审

- 原当日报告续记六项确认问题及FE-BUG-42，保留源渠道真实破坏、集合元素及默认语言首红、精确编码/升版去重/旧版本导出证据；补齐作业包整组目标校验与零写入回归，维护API、Workflow设计、运行手册、OpenAPI说明及用户文档，未删除历史快照或扩大维护旁路。

## 2026-10-27 配置复制与矩阵Bug续审

- 新增当日审查/验证及配对前端报告，保留26日原始证据；原API协议、运行手册、用户说明与OpenAPI基准语义同步。纠正初始化省略目标会广播、已退役Pipeline配置资源、同步日志分页及收据执行链的过期描述。普通分页和DAG节点上限保持现有契约，逐文件任务继续记录剩余范围。

## 2026-10-27 初始化异步边界续审

- 原Bug审查任务继续核对初始化面板的校验、重复点击、操作者/权限和关闭重开边界，修复及首红/回归写入原任务记录，当前用户与运维说明同步；未新增规约或改变范围。

## 2026-10-26 Bug续审证据与范围更新

- 维护原日期Bug报告、验证记录和待办总表，补齐代码清单漏盘入口，按内容摘要保留已审/部分/待审边界；配置同步原键恢复、目标校验、事件冻结集合和旧初始化提交结果修复同步现行运维与用户文档。规约条款不变，首红与工具错误保留。

## 2026-10-26 前后端CI结果契约统一

- 前后端共享执行器统一五种状态、原因、参数错误和失败汇总；旧失败诊断保留，结果字段单行编码。保持阻断退出码、分组/模式控制及required checks边界，验证复用既有门禁自测入口，不跑业务全量测试。

## 2026-10-26 SIM配置包脚本归位

- 将 `scripts/fix-fixture-xlsx.py` 移至 `scripts/sim/fix-fixture-xlsx.py`，同步仓库根目录定位、动态加载测试、SIM/提交检查/CI入口及现行文档；旧验证记录和统计快照保留原历史路径。工作簿内容及业务行为不变。

## 2026-10-26 Skill元数据与条件参考整理

- 复核现行Skill界面元数据，保留已有中文名称、短说明、调用策略和依赖；明确界面显示与`SKILL.md`任务匹配的不同职责。个人偏好不复制到各技能，不机械创建references。
- 文档治理中历史证据保留及全量提炼方法原文移至按需参考，原入口标题与DOC-1／DOC-2锚点保留并说明何时加载；原始方法和反例无删减。详细结果见[复核记录](audit/document-script-skill-review-2026-10-25.md)。

## 2026-10-26 Bug 续审与验证补证

- 增加配置同步原请求核对契约和前端恢复状态；保留目标身份真实 HTTP/审计首红、70 项同步关联及 36 项事件关联验证，记录数字 JSON 目标成员查询修复。原未知状态与部分事务边界保持不变。

- Trigger 准入与排水补充三入口真实队列交错首红及 45 项回归，记录合法请求夹具修正和 MockMvc/真实服务验证边界。

- 批量日生命周期收敛到既有 Orchestrator 所有权，移除 Trigger 重复状态写入；记录真实组件扫描首红、14 项定向验证及 7 份退役来源摘要，更新设计和运维说明。

- Dispatch 完整模块测试先在 `batch-test-support` 的 Mapper 状态写入约定失败，定位到 Orchestrator 终态收尾 SQL 写死 `FAILED`；改由 `StepInstanceStatus.FAILED` 经具名参数传入。约定测试 2 项、收尾单测 10 项和真实 PostgreSQL 集成 1 项通过。一次集成重跑因本机 Python 监听端口与 MinIO 动态映射端口冲突失败，重新分配端口后通过。随后完整测试暴露 `PrivateTempFilesTest` 在子进程尚未建锁文件时抢先修改其时间戳，现由子进程持锁后创建就绪标记；该测试 7 项通过，Dispatch 及依赖模块完整测试最终退出 0。

- SFTP 断连池启用取消即移除排队任务；两条线程不响应中断、20 个任务取消的回归先红后绿，目标服务挂起与恢复仍需环境验证。

- Pipeline 进度 dirty 发布器补成功后登记、同时间戳稳定分页和节流保留游标；发布异常日志净化。单测与真实 PostgreSQL Mapper 回归先红后绿，目标环境高并发与真实 SSE 收件仍按专项范围验收。

- 前端认证资料绑定请求代次和会话切换，保留退出/新登录/租户往返首红及 43 项回归；快速入门同步当前资料边界。

- Workflow 空节点/边增加输入拒绝契约，记录 101 项后端关联回归；前端共享确认、Workflow 详情、Worker 与快照补 46 项证据和现行运行边界。

- 前端审批、分区与依赖等待补充确认上下文守卫和 19 项正反例，运行指引、日期证据与逐文件状态同步。

- 补充日历夏令时回拨缺陷的首红、14 项定向回归及现行日切运行规则，保留首次重叠与缺失时刻的既有边界。

- 更新 Worker 批次退出、遥测输入、前端实例/告警/Workflow 上下文的现行协议和运行说明；记录真实失败、94 项后端定向证据、17 模块编译和前端最新统一回归。全局命名阻断现已解除，覆盖清单继续保留未审状态，不把已确认缺陷关闭写成全工程逐文件审查完成。

## 2026-10-26 全工程 Bug 续审证据

- 双仓新增逐文件范围、内容摘要与审查状态，区分已审、部分审查和未审；本轮补偿/死信与 Outbox 权限修复、前端状态/设计器及重投修复均保留日期证据。覆盖进度回 待办总表，不把盘点或回归通过写成全工程审查完成。
- ADR-006 保留原始论证并修正 REQUIRES_NEW 不释放外层锁的事实；补偿 Runbook、Console 协议和配对前端当前使用/架构说明更新实际边界。

## 2026-10-26 后端 Bug 运行复现与修复

- 修复 9 项专项审查发现, 同步 SDK 消费确认、Worker 发件箱恢复、readiness 超时/轮转、Workflow 冷热监控、渠道停用与配置包说明字段的权威文档。V359 仅增加等待扫描部分索引。
- 定向运行验证、失败首因、隔离依赖与清理边界见[整改验证记录](verifications/backend-bug-remediation-2026-10-26.md)。审查原始证据保留, 待办总表 追踪当前状态; 未部署或提交。

## 2026-10-26 后端 Bug 专项审查

- 在 `fix/wdi-current` 对完整本地变更清单及高风险链路执行 Skill 审查，确认 9 项当前缺陷并登记 待办总表；未修业务代码，未编译或执行应用测试。
- [审查报告](review/backend-bug-review-2026-10-26.md)区分存量缺陷、新增回归、源码证据、Helm 双 Release 渲染复现和未覆盖范围，包含逐项修复验收条件。

## 2026-10-26 维护窗口定向通知抑制

- 共享维护状态联动 Alertmanager 有限时长控制信号；只抑制同部署、指定服务的可用性通知，提前结束与到期解除，不关闭告警计算或修改业务恢复事实。
- Docker/Helm 对齐部署范围，补未确认/超时告警；仅将已确认维护拒绝标记为 `maintenance=planned`，HTTP 错误率排除预期请求并保留真实 500、状态失联 503。前端同步窗口和服务编码提示，详见[维护 SOP](runbook/maintenance-mode.md#10-维护期通知抑制2026-10-26)与[验证记录](plans/maintenance-degradation-hardening-plan-2026-09-29.md#2026-10-26-维护通知联动补齐)。

## 2026-10-26 Compose 应用停机宽限

- 8 个应用服务统一配置 `stop_grace_period`，默认 `300s`，由 `BATCH_APP_STOP_GRACE_PERIOD` 覆盖；部署 overlay 继承该配置，同步环境模板和[部署手册](runbook/docker-deployment.md#应用容器停机宽限)。
- 本地 `stop-all.sh` 的 30 秒等待保留为开发便利例外，明确其长任务中断边界。`docker compose config --format json` 验证默认值、覆盖值及部署叠加共 7 组、56 个应用服务配置通过；配置默认值同步、环境变量治理、env Shell 安全、文档结构及差异空白检查通过。未编译、未运行应用测试或真实启停验收，现有容器未重建。

## 2026-10-26 审查与治理技能职责收敛

- 保留四个既有主入口：[双仓治理总控](../.agents/skills/cross-repo-governance-review/SKILL.md)、[后端工程与规约治理](../.agents/skills/project-engineering-review/SKILL.md)、[代码Bug与变更审查](../.agents/skills/code-review-and-gates/SKILL.md)、[对抗式安全与故障审查](../.agents/skills/adversarial-system-review/SKILL.md)。一次请求选一个主入口，专项按需加载；同基线结果直接复用。
- 用户完整清单按两个3分为3a/3b，保留[25工作包及规范补充](../.agents/skills/project-engineering-review/references/backend-convention-coverage.md)；[Bug确认与失效机制](../.agents/skills/code-review-and-gates/references/bug-mechanisms.md)统一归代码审查。撤回本轮两个重复入口，保留有效方法及原始历史证据。
- 补充测试SQL/JDBC、实体映射、条件/嵌套调用、对象引用、i18n key与环境切换、数据结构/策略/工厂等细项，同步AGENTS、指南和[覆盖复核](audit/backend-convention-skill-coverage-review-2026-10-26.md)。技能/文档验证与实际Bug扫描、业务验收分别记录。

## 2026-10-26 旧实例级作业 SLA 终态补报与监控缺口复核

- Job SLA 扫描补查扫描间隙内已结束的非演练终态实例；对旧 `deadline_at` 和 `expected_duration_seconds` 使用真实 `finished_at` 判定，并在 CAS 标记后重读实例，以处理扫描期间从运行态提交为终态的竞争。真实 PostgreSQL Mapper 与扫描恢复测试共 47 项通过，详见[专项计划](plans/job-workflow-sla-completion-plan-2026-10-25.md)。
- 事件与可用性静态审查新增 OBS-ENV-05/06：Import 到达事件缺少执行结果/新鲜度监控且存在扫描器关闭时误报触发成功；HTTP 5xx 规则不构成用户路径 SLO，尚无黑盒探测、通用 HTTP 延迟告警或量化目标。未运行 promtool、监控栈或目标环境探测，详见[SLO/SLI 目录](runbook/slo-sli-catalog.md#2026-10-26-事件与用户路径可用性静态复核)。

## 2026-10-26 Workflow 根级监控配置闭环

- 在租户配置包中加入 Workflow 根级监控策略 sheet，并同步更新配置包设计和 SLA 权威说明；配置包校验/应用定向 23 项通过。
- 策略 Mapper 改为显式列映射；真实 HTTP 集成发现并修复 MyBatis 默认未启用下划线转驼峰导致策略 GET 返回默认值的问题。Service/Mapper 9 项、Console API/RBAC PostgreSQL 集成 10 项通过，迁移到 V358。
- 待办总表 更新事件/可用性环境验收责任，明确栈外监控、Kubernetes 目标清单、Kafka 部分 Broker 阈值及 Docker/Helm 最终收件演练仍开放。



## 2026-10-26 告警最终收件幂等与发生/恢复联验

- Alertmanager 告警经 Webhook 投递时，将按实体、接收端和发生/恢复阶段形成的稳定 cursor 编码为 `Idempotency-Key`；失败后重试保持该键，恢复通知使用独立键。
- 新增真实 PostgreSQL 与本地 HTTP 收件端集成测试，验证 Console 接入返回 503 后不写成功回执、重试成功后分别写入发生/恢复回执，投递日志保留失败与成功结果。该证据不替代真实 Alertmanager/Orchestrator 联合发送或目标环境验收。

## 2026-10-26 Workflow 子作业事件监控补漏

- 开始/完成时限扫描现在覆盖尚未创建 `job_instance` 的 Workflow 子作业触发请求；等待门禁不计时，释放时间参与资格计算，实例创建前后沿用稳定请求告警身份。自动解除按实际执行起点、作业终态或明确机会关闭事实判定。
- Job/Workflow 候选、发射、调度与恢复定向验证 42 项通过，其中 29 项真实 PostgreSQL；未启动观测栈或发送真实通知。外部最终收件及 Docker/Helm 故障验收仍待执行。

## 2026-10-26 事件与可用性监控补充

- 更新 SLO/SLI 目录和观测栈 Runbook，补录 Prometheus 自监控、Alertmanager 目标缺失、Docker 固定依赖与遥测后端目标缺失检测，以及 Job/Workflow 监控调度静默停摆告警的口径与验证边界；持续保留栈外监控、Kubernetes 动态目标清单、Kafka 拓扑阈值和最终收件验收为环境责任。

## 2026-10-25 WDI本地收尾补证

- B201更新[本地收尾证据](verifications/wdi-local-closure-2026-10-25.md)、待办总表、总计划与矩阵：SSE票据修复、共享Worker相同源码证据复用、5万条六臂归档对照及49个不同归档用例通过。保留原失败、共享环境与容量/安全工具边界，不重复全量SIM；数据库目录和探针README同步局部JIT设置。

## 2026-10-25 全量文档与脚本方法复核

- 对后端及配对前端2157个去重来源进行全文静态盘点并逐域人工交叉；保留原始文档与脚本，生成[逐文件覆盖](audit/document-script-skill-coverage-2026-10-25.csv)和[范围/验证记录](audit/document-script-skill-review-2026-10-25.md)，不把资料盘点宣称为脚本实跑或逐行业务验收。
- 新增应用发布晋级与观测实施治理两个项目技能，补充既有领域的运行时、快照、恢复与验证方法；同步AGENTS与技能使用指南，保持按需加载和实际操作授权边界。


## 2026-10-25 历史经验原文恢复与技能提炼

- 撤回前两批120篇历史正文的删除决定，按原路径恢复并标明原日期/基线；恢复7个分类索引。当前规范更新继续保留，历史原文不因摘要承接而删除。
- 将可复用调查、反例和验证方法写入既有领域技能的按需参考页，补充文档技能的原始证据保留规则；[逐篇映射](audit/archive-experience-skill-extraction-2026-10-25.csv)记录来源、哈希和方法去向。旧数值、缺陷状态和历史PASS不继承。
- 恢复2条原始手册原有危险操作预算，数值与删除前相同；不新增运行操作、迁移或编译/应用测试。


## 2026-10-25 现行文档图整理

- 双仓图块统一分组、短标签及明暗主题，转换 ASCII 流程并拆分宽图；核对根运行、Worker/SDK、Outbox 与 Pipeline 等图义，归档写入范围为空。
- 新增[逐文件记录](audit/document-diagram-refresh-2026-10-25.md)并固化图表维护约定；渲染、静态检查和未通过的体积门禁分别记录，不提升为产品验收。


## 2026-10-25 剩余归档全量核对

- 核对149个归档文件，删除110篇重复/失效正文和4个空分类索引；31份原始审计、代码来源或实际执行证据保留日期与适用性。有效规则、操作边界、测试方法和历史统计直接更新既有文档；逐文件理由与原字节哈希见[处置清单](audit/archive-document-disposition-2026-10-25.csv)。
- 按当前源码纠正批量传输的CLAIM/REPORT、逐项事务和配置开关描述；服务端灰度字段未消费登记待办总表，未改运行行为。仅缩减被删除手册对应的2条破坏性命令基线记录，不扩大豁免。


## 2026-10-25 功能收尾验证证据

- 更新 readiness 持久等待和 UNKNOWN 恢复的运行说明，区分请求登记、根请求绑定与 Worker 实际开始时的授权消费。
- 配置导入补齐编译、事务、缓存失效和 dry-run 的 70 项定向证据；新增 [功能收尾验证](verifications/wdi-functional-closure-2026-10-25.md)，保留首红、共享构建冲突和最终 78 项受影响回归的实际边界。正式验收矩阵数量保持原口径。

## 2026-10-25 现行文档归位

- 将仍然有效的扩容与租户路由、到达组坏数据处理、Worker 职责范围和 Workflow 编辑器设计收敛到现行 Runbook、ADR、架构边界与设计文档；已撤销、重复或仅剩章节存根的历史副本直接删除，不再维护 `docs/archive/architecture`、`docs/archive/design`、`docs/archive/standards` 三个空分类。
- 统一修复现行文档、ADR、待办总表、审计索引和 Runbook 对上述旧路径的引用。一次性容量与审计证据仍保留在相应日期化验证/审计记录中。

## 2026-10-24 固定字段响应构造可读性

- 将 Console 审批、审计、Outbox、批次日、告警、死信、补跑、Worker、作业实例/分区/步骤、配置发布/密钥/变更、文件、通知及 Workflow 查询的固定字段响应映射改为具名 Builder；相关测试夹具同步具名赋值。
- 将 Orchestrator 的 `EffectiveTaskConfig`、`JobTaskResponse`、重放会话/操作/明细、Worker 注册、结果版本、数据质量规则和 SchedulerSnapshot 配额/队列响应对象改为具名字段映射。record 字段、顺序和构造器保持；依赖快照防御性复制、JSON 字段名、脱敏、错误渲染与时间取样位置保持。
- 仅做源码字段顺序、调用位置与差异静态核对；未编译、未运行测试。

## 2026-10-24 批次日固定 Mapper 投影类型化

- 将批次日列表/窗口、调度 occurrence 和作业统计4个固定列 Map 投影改为具名视图及有序 resultMap，Console 响应转换和映射断言源码同步更新。既有 SQL 过滤、计数、排序和分页保持；只做静态核对，未编译、运行测试或 MyBatis 映射。

## 2026-10-24 配置导入运行时失效治理

- 租户批量初始化/同步与 Excel 配置包导入现在按实际变更注册事务提交后缓存失效；dry-run 跳过托管单作业 Workflow provisioner，避免试运行意外写库。补充初始化断言源码、配置生效契约和[影响审计](audit/runtime-config-import-impact-2026-10-24.md)。只做静态语义核对，未编译、运行测试或操作数据库。

## 2026-10-24 实体与具名构造治理

- 实体及构造治理：盘点101个实体，保留14个行为访问器；30个生产文件整改48处构造调用，以具名工厂、Builder/toBuilder和已有短构造表达字段。固定通知重试审计证据改record，JSON完整字段比较保持；123多null候选逐项裁定为38整改/85保留。只做源码与语义核对，未编译或测试，见[专项记录](audit/entity-and-constructor-governance-2026-10-24.md)。

## 2026-10-24 测试SQL与断言集中收尾

- 测试 SQL/断言集中整理：102 个 Java 测试文件提取 24 个 SQL 实参、1504 个 JDBC 结果，62 个轮询查询仍在原回调执行；SDK 子进程普通业务写入统一 JdbcTemplate。修复 Shell 兼容守卫默认枚举删除路径缺口，补 3 个回归源码；只静态核对，未编译或运行测试。见[专项记录](audit/test-sql-and-assertion-governance-2026-10-24.md)。

## 2026-10-24 双仓表达式可读性集中整改

- 在现有开发工作树集中拆分已确认的嵌套方法/构造实参，并提取 287 处有业务含义的复合判断；两批合计后端 222、前端 24 个不同源码文件。保留求值顺序、短路、异常/回调/事务位置及普通链式调用。
- 修正归档诊断探针直接 stdout 输出，改为中文参数化日志；新增[条件逐项证据](audit/compound-condition-readability-2026-10-24.md)与[19 项治理台账](plans/development-worktree-governance-2026-10-24.md)。仅完成所列静态范围，未编译、未运行应用测试或数据库；整体治理未关闭。

## 2026-10-24 摘要键与Spotless收口

- 核实5条命中为2处真实混用和3处误报；统一已有键常量，检查器按Java词法及静态导入来源识别引用，新增9个正反例，未扩大豁免。28项守卫、全仓摘要键、14文件Spotless及55项Java回归通过，待办总表两项关闭，证据见[后续记录](audit/worker-pipeline-description-drift-review-2026-10-24.md#后续摘要键与格式修复2026-10-24)。

## 2026-10-24 Worker与Pipeline描述漂移核查

- 统一四类文件Pipeline与五类内建Worker口径，修正IMPORT阶段、旧定义表来源、扫描登记和健康检查职责；保留并标注早期设计/行数快照。核查清单、78项初轮回归及后续门禁闭环见[审查记录](audit/worker-pipeline-description-drift-review-2026-10-24.md)。

## 2026-10-24 平台旧表退役与DQ归档收尾

- 通过V347增量退役5张旧平台表及4张无独立用途镜像，补齐保留版本号位；旧迁移保持本轮开始内容，空库初始化不承诺旧库兼容。逐表初衷、替代者和退役理由见[实施记录](audit/database-table-necessity-review-2026-10-24.md)。
- 清理旧Pipeline API/兼容别名/前端入口、定义ID、DB回退、seed与旧配置sheet；DQ冷证据接通原子搬运、完整行核对、冷热回查和直接清理保护；既有其他数据库专项状态不变。


## 2026-10-24 数据库表必要性审查

- 对当前开发工作树与V346双库190张逻辑表建立[必要性报告](audit/database-table-necessity-review-2026-10-24.md)和逐表清单，区分退役候选、旧Pipeline模型、归档生命周期缺口、审计目录与环境表；同步待办总表和审计索引，仅审查未删表。


## 2026-10-24 Workflow系统资产适配

- 按开发工作树核查 architecture/design/api/sdk/dict 全部168资产；更新原文中的根运行、原语、系统Pipeline、图/日期/去重/义务/回执及ADR适用性，保留历史证据。
- 补录现有内部批量claim/report与非幂等开始标记、执行配置与Replay字段；纠正SDK直接派task示例和路由、设计器旧路径与节点能力说明。黄金样本行为值不变。
- 总方案、待办总表和目录索引链接[逐文件报告](audit/architecture-and-contract-assets-review-2026-10-24.md)；通用SDK Replay及WAIT画布保持明确能力边界，不据文档静态通过关闭行为/发布验收。


## 2026-10-24 非 ADR 目录用途命名

- 脚本、迁移与验证证据按用途命名，同步有效路径和索引；支持材料旧引用改指当前业务主题文档。V183/V184 按空库部署，保留 SQL 字节和版本，不提供历史兼容。

## 2026-10-24 质量规则与顶层目录职责

- PMD / SpotBugs 规则原样迁到 `config/quality/`；同步 Maven、规则回归、CI 手册、开发手册和架构事实入口，移除 `build/` 的源码例外。补齐 config / deploy 根级索引和质量目录说明，保留既有运行产物路径。

## 2026-10-24 整合收尾证据口径对齐

- B189–B190按实际报告区分PMD/单元组件/数据库与方法复验；保留中断和首失败，补当前工作区secret扫描原件；修正归档性能“从未EXPLAIN”和旧9候选未核实的过时口径。

- 总计划、验收总览与 待办总表 同步 B187–B188 集中源码整理状态；历史 B172/B182 行为证据与本轮尚未统一编译/回归的源码分开记录。
- 批量发起及独立预检待办按用户决定和 B173/B182 证据更正；旧 V284 迁移数量保留为早期快照，数据库专项按关键数据安全缺口优先、不扩大治理范围。

## 2026-10-24 文档目录与日期策略校正

- 完整实施与验证边界见[脚本及CI治理审计](audit/script-and-ci-governance-review-2026-10-24.md)，按连续十项要求逐项登记；真实仓库契约与高风险操作未审查项进入待办总表。

- **脚本与 CI 索引治理**：统一 Shell/Python 头部用途与用法，校正说明性英文注释；零散 tools/observability/staging 入口归 dev/ops，scripts/db 与 Flyway 分工保持。补齐 workflow/action 及脚本/SQL 索引，现有门禁检查真实跳转、用途、脚本头与语言；CI 基线集中到 baselines，Java 抑制预算由265收紧为256，SQL零预算保持且兼容目标分支旧路径。

- 归档按当前职责重分类，建立逐层 README 的文档跳转与用途；ADR 关联旧方案改用业务主题名。索引守卫同时检查当前/归档的真实链接、用途与子目录入口。
- 所有带日期文件统一 YYYY-MM-DD，月度/H2 与原无日期阶段文件按正文或 Git 首次来源补齐真实基线日期；规划周期保留在主题/正文，记录命名依据。

- 新增长期文档路由指南，明确“我要做什么去哪里找”和系统各类变更应更新哪些原文档、阶段方案、日志及日期证据；AGENTS 与文档 Skill 只保留入口和必要执行规则。
- 当前目录收敛为16个：取消 analysis/backlog/spike；台账与阶段方案集中在 plans，审计评估统一由 audit/review 承接，探索结果按阶段方案/验证/ADR/归档管理。
- 36份 SQL/JSON/XLSX 测试 payload 迁到根 test-data，SHA-256保持一致；同步调用方、生成器、fixture 检查和 CI 路由，自动本地验收问题产物改入 reports/acceptance。旧命名策略改为兼容跳转，保留唯一规则源。

- `analysis/` 收敛为 待办总表 与硬化台账；架构边界、计划、审查、验证和历史快照按职责迁移，保留原日期。
- 更正行业对标历史方案的无日期命名；把 pre-push 持续刷新的 Java 可读性机器清单归入 stats/，持续守护总账归入 standards/，两者使用无日期名；脚本兼容矩阵与日期化实测记录分离。

- 长期有效的运行时兼容契约、文件完整性 sidecar 设计去除文件名日期。
- 已完成或被替代的审计、POC、优化记录迁入对应归档目录并保留原日期。
- 区分上线审计方法与结果：无日期检查清单归入 `standards/`，真实审计报告保留日期归入 `audit/`；GitOps 接入和字段映射设计持续维护，使用无日期名。
- 补查无日期的历史成熟度、容量、时间轮、深度分析、修复记录和覆盖矩阵，按正文基线日期移入归档；旧压测与 Worker Stage 结果归入日期化验证记录。
- 按“原文档资产持续更新 / 增量报告按日期留痕”分类；归档统一主题在前、原日期在后，多版本同时保留版本与日期，跨日记录使用完整起讫日期。
- 统一日期前缀、LOC 的 lean 后缀、半年计划名、全仓架构审计汇总及对象生命周期手册名称；ADR 和通用约定名保留。章节导航映射恢复为持续维护的设计资产。
- 同步代码注释、Skill、机器契约及角色路径引用，并由日期命名门禁检查风格和归档日期。


### 2026-10-23

- **Workflow 整合方案补充运行观测迁移**：明确 TriggerRequest、WorkflowRun、WorkflowNodeRun、JobInstance、partition/task 的指标和告警关联，区分根运行/批日指标与 Job SLA/Worker 执行指标，并要求分别验收两段启动时延、计数口径、低基数标签、告警去重恢复及 Prometheus/Helm、Grafana 和 Runbook 同步。现有 SLO/SLI 中仍有旧实例口径，登记到 I6 和待办总表，待逐项核查，不表示观测实现已完成。
- **验收进度区分本地收尾与正式关闭**：将 R12、R21、R23、R24、R26、R29 标注为适用本地范围已完成；本地收尾完成为 26/36（20 项正式关闭 + 6 项本地例外完成），正式 R 关闭仍为 20/36，另有 10 项本地待办。六项 R 状态继续保留“部分验证”，直至各自例外范围和正式关闭条件得到处理。

### 2026-10-22

- **Workflow 整合方案补充批量触发承接项**：记录旧 Console Job 批量触发入口的逐项成功/失败和幂等语义，区分 Worker 批量 claim/report 与批量发起；将调用方盘点、是否提供 Workflow 批量入口、实现条件和验收要求登记到整合计划及 待办总表。此记录不代表替代 API 已实现或该能力已获退役确认。
- **Workflow 整合方案补充 Job dry-run 预检对照**：记录随 Job trigger 路由退役的 `dryRun=true` 校验能力，并将其与仍存在的独立 DryRun Plan API 区分；调用方和校验等价性尚待核实，不据接口仍存在宣称能力等价。
- **Workflow 整合方案补充 Worker 批量回报状态**：区分仍存在的 Orchestrator `report-batch` 服务方法和 Worker 当前逐任务 report 的调用方式，并将是否启用批量回报及其部分成功/恢复验收纳入 I6 和待办总表；不将其误报为已删除或生产链路已启用。

### 2026-10-21

- **Workflow 全新库切换的 OpenAPI 门禁范围**：`check-openapi-breaking.sh` 只对 ADR-048 明确退出的旧 Job 根路由、租户 Pipeline 字段及 Workflow 节点 Pipeline 关联登记精确例外，并覆盖新 Workflow 身份/版本和补偿目标契约；其它 breaking 仍失败。Console OpenAPI 破坏性差异门禁与配对前端生成类型检查通过。
- **Worker Core 嵌套调用可读性**：`TaskDispatchExecutor.execute` 将已认领消息构造为 `PulledTask` 的阶段命名，再交由执行包装器运行；流水线定义读取先命名查询参数与数据库行，再映射为领域定义；执行上下文 job code fallback 与字符串化、直接 topic 后缀提取与正则转义、步骤完成摘要序列化与错误文本限长，以及响应摘要 Map 构造与 JSON 序列化均分步命名。各调用顺序、查询筛选及未认领返回语义保持不变。
- **Worker Dispatch 嵌套调用可读性**：Dispatch ID 的 TASK_ID/旧字段回退与字符串化分步命名；摘要 digest 字节与十六进制文本、邮件发件人/收件人清理与地址解析各按业务阶段命名，保留字段回退优先级、digest 计算次数、收件人分隔符处理及消息写入顺序。
- **Worker Import 嵌套调用可读性**：列映射先解析源行字段值再按映射类型转换；Load context 按原始实参求值顺序命名租户、作业、trace fallback/stringify 与 worker 值；显式映射依次规范化源列、目标列、类型和格式后构造 record；校验规则配置先按 snake_case/camelCase 优先级选值，再转换为 Map 合并；控制总额字段 alias 选择与文本归一、记录/数据集 issue 脱敏及结果组装分阶段命名。保留 fallback eager evaluation、getter 次数、字段优先级与异常时机。
- **开发分支设计模式审查**：抽查配置 Handler/Registry/Policy、Trigger 用例边界、跨模块 Adapter 与 Outbox；登记配置初始化处理器与 Trigger 核心服务两项 P3 职责边界改进，其它抽查未发现有证据的模式误用。见[审查报告](audit/design-pattern-review-2026-10-21.md)和 待办总表。
- **R25 UNKNOWN 恢复操作边界澄清**：补偿 Runbook 与整合计划同步说明当前代码会拒绝 UNKNOWN 死信重放，外部核对本身不会解除平台围栏；一致的凭证驱动恢复契约仍待确认后实施。没有修改运行行为。相关待办见 待办总表。

- **开发分支代码、安全与性能审查**：登记 5 项待整改系统问题与 1 项规范问题；记录恢复/Go 参数最小复现、归档重复汇总风险及 Gitleaks 9 项测试凭据候选，明确未完成全量安全/容量验收。见[审查报告](audit/development-branch-code-review-2026-10-21.md)及 待办总表。

- **Import BATCH_UPSERT checkpoint 幂等约束收口**：缺少 `conflictColumns` 的模板在业务写入前失败关闭；删除运行时开关及其默认参数目录项（V333）。Import 定向 PostgreSQL/插件/续跑回归 43/43 通过，空库迁移及 catalog/seed manifest 核对 1/1 通过（329 个版本迁移至 V333）；R25 仍有其它 Worker/插件和人工 UNKNOWN 恢复边界未关闭。详见[执行记录](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-21-b3-r25-import-upsert-幂等默认与回归)。
- **本地 Console JWT WARN 根因修复**：`start-all.sh` 现在通过公共环境加载器将 `.env.local` 注入裸 JVM；脚本 readiness 回归 35/35 通过，专用 screen 会话中的 Console API health 为 UP，当前日志没有弱默认密钥 WARN，运行审计 12/12 通过。详见[执行记录](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-21-本地裸-jvm-启动环境变量与-console-jwt-warn)。
- **SIM Stage 25/26 MinIO 残留输入收尾**：成功阶段结束后、Import Worker 恢复默认扫描前，按 SIM 自有命名规则删除并复核输入；成功退出时再次兜底清理，清理失败使 SIM 失败。闲置测试 Compose 环境及其旧测试数据库已按项目所有权清理，活动 JAR 数据库对保留。详见[执行记录](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-21-sim-stage-2526-minio-残留告警与本地测试环境收敛)。
- **R19 空租户配置导入与复制验收关闭**：全新 PostgreSQL 数据库下，完整业务配置包真实 HTTP 导入并通过 tenant-copy API 复制到空租户，覆盖全部 9 种受支持配置类别；修复日历 Mapper 别名读取及文件通道脱敏 JSON 为空的问题。验收矩阵更新为 19 项已关闭、16 项部分验证、R24 未开展专项验收；部署环境门槛仍按 EX-04 保留。详见[执行记录](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-21-b4-r19-空租户完整配置包导入与复制)。

### 2026-10-20

- **R25 重放操作范围**：ADR-049 已批准，记录日期区间、失败 Workflow 节点及整条 Workflow 重放的身份、快照、终态和副作用语义；当前按计划实施，日期区间父操作支持租户范围的历史、聚合进度和逐日子 session 明细。已有配置与结果版本的真实 PostgreSQL 证据及剩余验收范围见[执行记录](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b3-r25-重放执行身份与补偿受理事务)。
- **R15 lease reclaim 重派路由修复**：修复数据库已清空 Worker assignment、但恢复 outbox 仍从旧实体读取 `selectedWorkerId` 并定向失联实例的问题。首红单测、修复后 reclaim 单测类 6/6 与真实 PostgreSQL invocation-fence 集成 1/1 通过；真实 Import Worker 两实例 PostgreSQL/Kafka E2E 已验证 I1 业务写入后强杀、reclaim 后 I2 完成、唯一业务记录及 I1 所有权拒绝；同场还核对唯一 Workflow/JOB/END/terminal outbox、实例计数、partition retry/dead-letter 与终态 invocation 清理；其它 Worker 类型/外部系统与高频矩阵仍开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b3-r15-reclaim-重派释放旧-worker-实例路由)。
- **R11 人工终态操作保留已接纳未派发请求**：首红复现顶层/子 Job `ACCEPTED` 请求被人工 `SKIP/CLOSE/RELEASE` 遮蔽；三种操作现共享 settlement fence，并在 fence 内检查未派发请求，存在时以 `STATE_CONFLICT` 失败关闭。真实 PostgreSQL 6/6、操作单测 13/13、结算邻近/独立 JVM 回归合计 26/26 通过，无迁移；R11 其余终态组合与混合多实例压力仍开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-人工终态操作保护已接纳未派发请求)。
- **R11 多实例混合接纳、人工操作与结算争用验证**：9 个业务日上以 PostgreSQL 屏障并发运行两个独立结算 Orchestrator、一个人工操作 Orchestrator 和九个请求准入事务；单项及整类回归均通过，整类 2/2。验证覆盖数据库准入触发器与共享结算围栏的受控并发，不代表吞吐或目标容量验收；R11 仍部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-多实例混合接纳人工操作与结算争用)。
- **R11 人工批日终态操作与 Trigger admission 围栏**：首红复现 `SKIP/CLOSE/RELEASE` 未持有共享批日 fence 时，新 Trigger 能越过尚未提交的终态更新；现将除 `FREEZE` 外的批日操作纳入同一事务围栏。三种入口真实 PostgreSQL 屏障 3/3、操作/关闭日/四进程结算邻近回归 18/18 通过，不新增迁移；R11 其它终态写入者与混合业务压力仍开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-人工批日终态操作与-trigger-接纳共享围栏)。
- **R11 自动批日跳过与 Trigger admission 围栏**：节假日、灾害 override 和依赖人工 `SKIP` 现在共用批日 fence；未派发计数覆盖顶层与父 Workflow 子 Job 请求，接纳先行时延后终态跳过，跳过先行时 Trigger 收到 `BDA01`。扩展后回归：根/子请求与双顺序 21/21、结算邻近 20/20 通过，无迁移。R11 仍部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-自动批日跳过与-trigger-接纳双顺序)。
- **R11 终态父运行的 WAIT 与子 Job 接纳围栏**：真实 PostgreSQL 复现父 Workflow 已终止、业务日仍开放时文件到达仍派发子 Job；现将 WAIT 收为 `SKIPPED`、停止后续探测，并由 V326 在数据库围栏拒绝终态父运行的子请求。开放日拒绝、既有关闭日 `BDA01` 和活跃 WAIT 正常推进定向回归通过；R11 其它终态组合及负载验收仍开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-终态父运行-wait-短路与子-job-准入围栏)。
- **R11 终止后的在途 Job 回报**：两 JOB Workflow 的首红复现终态父运行下，首个在途 Job 成功回报会触发 V326 `BDA02` 并回滚 REPORT。统一节点派发入口现在会停止已终态 Workflow 的 DAG 推进；真实 PostgreSQL 验证成功回报仍提交、后继请求为零，并与原有结算双顺序回归合并通过。R11 继续部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-终态父运行下在途-job-回报与派发收口)。
- **R11 在途 Job 回报与父运行终止并发重读**：PostgreSQL 屏障首红确认 REPORT 可持有旧的活动父运行快照；节点释放入口现按批日围栏→父 Workflow 行锁重读当前状态，终止先提交时不派发后继。派发单测 16/16、并发及结算回归 4/4 通过；R11 仍部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-在途-job-回报与父运行终止并发重读)。
- **R11 在途 Job 回报与父运行终止双顺序**：新增 PostgreSQL 屏障验证终止先提交时跳过后继，以及 REPORT 先持锁时先写后继请求并创建活跃 JobInstance，终止等待 REPORT 提交；派发单测 20/20、并发与结算集成回归 5/5。后继 Job 的业务终态与结算仍按既有活跃子 Job 验收边界推进，R11 保持部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-在途-job-回报与父运行终止双顺序屏障回归)。
- **R11 occurrence 写入与空日结算复核**：确认 catch-up 新请求在批日 fence 内接纳、misfire 审批维持既有阻塞义务，planner 以配置 revision 与 coverage 事务防止旧扫描覆盖；相关 PostgreSQL 定向回归 10/10。该证据补充 occurrence 写入者核对，R11 继续部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-occurrence-写入与空日结算围栏适用性复核)。
- **R11 终态父运行下子 Job 失败报告**：将 Worker 成功/失败回报都纳入终态父 Workflow 测试（失败场景走 FAILURE 边），确认终止先提交时无后继；REPORT 先持有父锁时按 SUCCESS/FAILURE 边接纳唯一后继再提交终止；四种顺序与活跃子实例结算回归合并 8/8。R11 仍部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-终态父运行下子-job-成功失败回报)。

- **整合验收指南结构优化**：按“当前状态→执行计划与范围边界→批次内验证流程→验证命令入口→最终放行条件”组织，并细分导航入口；矩阵仍是 R 项状态唯一来源，执行日志保存逐次命令、结果和源码指纹。明确非严格启动审计不代表 WARN 审计通过，历史 `UNKNOWN` 失败不能由局部审计覆盖。

- **R11 父运行终止与活跃子作业结算边界**：修复批日指标只看根 WorkflowRun、忽略仍活跃的关联 JobInstance 的缺口；真实 PostgreSQL 两提交顺序验证结算保持 IN_FLIGHT，子作业终态后再收敛为 FAILED；其后补齐五种活跃 Job 状态逐项通过生产结算器的回归。未覆盖的文件/节点组合和负载验收仍开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-终止父-workflow-与活跃-job-子实例结算)。

- **R11 Console MANUAL 接纳与结算竞态证据**：验收矩阵和执行日志补入真实 Console HTTP→Trigger→生产结算器的双顺序验证，覆盖同 JVM及独立 Orchestrator JVM。仅补充该入口的局部证据，R11 与联合验收仍保持开放。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-console-manual-workflow-接纳与结算双顺序)。

- **R11 Workflow RERUN 与结算竞态证据**：真实 Trigger HTTP 和生产结算器覆盖接纳先行/结算先行、同 JVM/独立 Orchestrator JVM；两种顺序均接纳并发布唯一 RERUN 请求，活动批日进入 IN_FLIGHT。仅补充准入竞态证据，不关闭 R11。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-workflow-rerun-接纳与结算双顺序)。

- **R11 文件束到达与空日结算双顺序证据**：当前源码 PostgreSQL 用例验证文件束先行时批日保留为 IN_FLIGHT，结算先行时拒绝迟到文件且不落请求或预期项。局部入口证据通过，R11 仍部分验证。详见[执行证据](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-20-b2-r11-文件束到达与空日结算双围栏顺序)。

### 2026-10-19

- **整合验证矩阵结构整理**：主文按“当前进度与下一步→R01–R36 状态/验收矩阵→范围与执行规则→测试入口/命令→最终放行条件”组织；矩阵前置，数据库专项与本地/外部例外移到范围章节，历史命令和局部证据集中在独立日志。当前状态只认矩阵 §2.1，局部通过不改变 R 项结论。

- **DQ 检查历史实例弱引用**：V325 保留 `data_quality_check.job_instance_id` 的可归档历史语义，同时让 Mapper 与数据库触发器按相同租户/实例身份加父行锁；直接 SQL 孤儿/跨租户引用被拒绝，已关联父实例的 ID/租户/业务日不可改写，归档删除仍允许。真实 PostgreSQL 并发、执行器、ResultVersionWriter 与新库 manifest 回归32/32通过；DQ 冷归档搬运/回查、REF-06与DBSAFE-3整体验收仍开放。

- **本地收尾例外与本地/外部分流**：验证矩阵 §3.3 将 EX-01 真实目标环境切换/回切、EX-02 当前不支持且无业务用例的可选跨 WorkflowRun 终态依赖、EX-03 依赖获批规模与恢复预算的目标容量签收，以及 EX-04 的目标环境部署/运行期观察/独立故障域恢复精确范围，暂时视作本地开发/测试收尾完成。代码、真实 PostgreSQL、隔离 SIM、strict/WARN（含原始 WARN `UNKNOWN` 分类）、故障注入和恢复脚本仍属本地待办；按用户要求暂缓的格式检查也只是本地未执行项，不是 EX。例外仅移出精确外部范围，不增加正式 R 完成数、不降低 D0–D5 发布门槛。待办总表 同步当前 12/23/R24 状态。

- **TriggerRequest 两类父引用历史身份**：V323 以父子行锁保护 JobInstance 弱链接；复用 V286 业务日围栏后的 WorkflowRun `FOR UPDATE` 准入锁，并禁止被引用的父 WorkflowRun 改写 ID/租户/业务日或请求重绑父运行/node 快照，同时保留两类父记录归档删除语义；移除未使用的 TriggerRequest 无保护直写 mapper。同步 待办总表 的 ALIGN-DB-REF 进度、首红、schema manifest 差异、定向与合并回归以及未关闭边界。验收证据见[整合验证矩阵](plans/workflow-daily-integration-execution-log-2026-10-14.md#2026-10-19-b1-v323-triggerrequest-历史父引用身份)。

- **整合验收批量推进规则**：将 R01–R36 明确为验收要求而非待跑测试数；新增 B1–B5 验证批次，将数据库身份、调度业务日、Workflow 执行恢复、配置与 Console 契约、容量与隔离部署分开收口。失败后只复跑失败项与受影响集合，最终 SIM/strict/WARN 审计放在源码冻结点；R24/R29/R36 等环境或契约门槛不伪装成可由重复测试关闭的项，不缩减验收范围或重算完成项。执行细则见[Workflow 与每日连续性验收指南 §2.2](plans/workflow-daily-integration-validation-2026-10-14.md#22-批次路线)。

- **Step 与 Task 完整归属**：V319 用数据库生成的空值安全键及原生复合外键约束租户、实例和可空分区；保留双方无分区与 Task/Partition 删除级联。冷热镜像同步，应用从 Task 复制身份、精确 FK 冲突返回稳定 CONFLICT。该切片属于 REF-04，生成列建表重写按全新数据库部署边界记录，整体数据库整改与迁移安全门禁仍开放。

- **JobPartition 父实例身份约束**：V318 为分区写入传播 `job_instance_biz_date`，并以租户、实例和业务日复合外键阻止错租户/缺失父项及父业务日改写/提前删除；应用创建路径和冷归档映射沿用相同身份；指定FK并发竞态映射稳定409，其它约束错误不误映射。真实 PostgreSQL 并发、创建、迁移、归档、Console 与 E2E 定向回归通过。仅关闭 REF-04 的这一关系切片，不关闭 REF-04/DBSAFE-3。

- **JobTask 分区引用身份约束**：V317 将 `job_task.job_partition_id` 的单列级联外键替换为同租户、同 JobInstance 的复合级联外键，保留 partitionless task；真实 PostgreSQL 负例复现、正负例及级联回归通过。该局部数据库证据不关闭 REF-04/DBSAFE-3；`job_partition` 和 `job_step_instance` 关系及应用预检仍开放。

- **JobTask 父实例身份约束**：V320 为含/不含分区的 Task 建立到同租户 JobInstance 的业务日复合外键；应用单/批派发、稳定并发冲突响应及冷归档日期镜像同步。新库迁移目录断言通过，两份platform seed重放后8条Task业务日均与父实例一致；两条tenant wipe先删Task再删Instance且保留白名单Task，定向回归2/2通过。该切片不关闭REF-04/08、DBSAFE-3，也不替代整合批次与SIM/strict验收。

### 2026-10-18

- **PROCESS staging generation 引用一致性**：实际 COMPUTE 在平台库持久化并轮换 staging generation，续跑阶段复用该代；业务 staging 行以租户、generation、batch key 复合 `NO ACTION` 外键绑定账本，OPEN 状态由触发器约束，应用 SQL 同样按 generation 隔离。新增 V312 及空库迁移/独立业务库脚本启动验证；自动清理协议仍未闭环，`deletion-enabled` 保持关闭。
- **PROCESS staging 清理失败关闭**：平台任务/恢复状态与业务库 staging 分离，年龄不能证明旧批次不可恢复。新增 `deletion-enabled` 开关并默认关闭行 TTL 与整分区 DROP；保留分区预建和年龄观测，启动审计展示开关及超期行。此保护切片不关闭 PART-02；跨库生命周期围栏、恢复与容量验收仍待完成。
- **PROCESS 阶段 invocation 围栏**：Worker 将当前 `partitionInvocationId` 放入步骤运行上下文；每个实际执行的 PROCESS 阶段在平台库事务中获取与 lease reclaim 相同的实例 advisory lock，并确认 task、partition、worker 和 invocation 仍是当前 claim 后才进入业务库阶段。真实 PostgreSQL 交错验证 reclaim 等待阶段事务释放锁，过期 invocation 不执行阶段逻辑。该围栏不闭合 staging generation/tombstone 回收协议，不授权自动清理。
- **应用外键守护与数据库约束逐关系配对验收**：数据库完整性总方案 §3.2、REF 逐表专题及 Workflow/每日整合验证计划统一要求，将每条关系分类为应用强引用守护、当前 DB-only 或有意保留的弱引用；验收逐列核对 FK 子键与父候选键、`MATCH`/NULL、`ON UPDATE`/`ON DELETE`/可延迟语义、父侧生命周期、应用写入口及 SQLSTATE/约束错误映射，并保留合法正例、直接数据库负例和并发证据。该治理要求不增加 REF/R 项或完成计数，也不代表现有关系已验收。
- **Outbox 应用引用守护与数据库外键对齐**：V306 为 `outbox_event` 建立含分区键的租户复合唯一键，为 delivery/retry 子表补齐 `outbox_event_created_at` 和三列 `NO ACTION` 复合FK；应用写入、双事务归档与迟到审计冷表回退使用相同身份，清理先删两类子表再删父事件。真实 PostgreSQL 定向合并回归31/31通过，另有分区约束目录断言1/1通过（共32个不同用例）。REF-02/DBSAFE-3/RT-6及全链路、分区淘汰、故障恢复和目标环境验收保持开放。
- **Workflow JOB 实例引用并发与归档顺序保护**：V305补齐V290租户检查缺少的父行锁和父侧删除/改键守护；热 `workflow_node_run` 仍引用时拒绝删除 JobInstance。成功实例归档暂缓被独立/其它 Workflow 热节点引用的 Job，待 Workflow 冷归档保留 Job ID 后再归档 Job；旧 wrapper 仍在同一事务中按既有顺序清理。租户清理SQL改为先删 Workflow 节点再删 Job。真实PG归档与清理回归22/22通过。
- **日历组与GROUP假期外键守护**：V304为 `business_calendar`、`calendar_holiday` 补同租户 `calendar_group` 复合FK，并以三列FK保证GROUP假期代表日历确属该组。真实PG多日历集成类23/23通过；源码无生产组管理写入口，数据库约束是当前直接写入边界。
- **日历假期应用守护与复合外键身份对齐**：V303将 `calendar_holiday.calendar_id` 单列引用升级为 `(tenant_id,calendar_id)` 复合 `NO ACTION` 外键；Console按请求租户解析相同日历ID后写入，数据库拒绝直接SQL或竞争写入产生的跨租户错配。真实PG日历协调类22/22、Console日历变更类5/5通过；错误映射核对通用处理代码，API竞态响应未独立注入，详见验证矩阵V303。
- **日历依赖数据库约束与应用守护边界**：V302为 `calendar_dependency` 增加同租户上下游复合外键和数据库并发防环触发器，真实 PostgreSQL 集成类21/21通过。当前未发现生产应用写入口，文档明确数据库保护已落地、应用 Guard 尚无适用入口；未来写入口须与DB身份、锁协议及错误契约一致。
- **JobInstance TriggerRequest 租户约束**：V300将分区 `job_instance` 的 TriggerRequest 单列外键升级为 `(tenant_id,trigger_request_id)` 复合外键，并调整引用索引为 `(trigger_request_id,tenant_id)`；同步分区迁移演练脚本。真实 PostgreSQL 空库迁移类2/2及Trigger/Orchestrator相关集成回归分别65/65、105/105通过；运行子树其它弱引用与完整归档验收继续开放。
- **Trigger测试清理遵循外键拓扑**：将去重和TriggerService集成夹具的全表删除收窄到各自创建的Workflow、请求及账本行，在每用例后清理，修正Outbox先于TriggerRequest清理。8类65/65定向回归单次Maven BUILD SUCCESS。

- **Misfire 请求引用与应用清理拓扑对齐**：V296为 `trigger_misfire_pending` 增加同租户 `NO ACTION` 复合外键，应用 Mapper 保留 Workflow/业务日/状态/审批校验；13项真实 PostgreSQL 定向回归通过，并按外键拓扑修正清理顺序。真实 Quartz misfire 集成类随后 8/8 通过。

- **Trigger Outbox 请求引用与应用事务对齐**：V297为 `trigger_outbox_event` 增加同租户 `NO ACTION` 复合外键；应用继续负责同事务父请求、payload 身份和业务状态，Outbox/Quartz 定向 PostgreSQL 回归 18/18 通过。

- **预期与定时 occurrence 引用对齐**：V295为 `expected_work_occurrence`、`scheduled_occurrence` 增加同租户原请求 `NO ACTION` 复合外键；同步记录应用层仍负责 Workflow、业务日、事件类型和请求状态校验，并补齐真实 PostgreSQL 定向回归与测试夹具顺序。misfire/outbox 账本及完整热冷恢复仍开放。

- **等待原请求与保留清理对齐**：引用专题§2.11、结构指南、触发手册及SQL目录同步V294的两类等待NO ACTION外键、到期终态子父顺序、冷热关联/恢复审计留存、有界原请求批次及直接实例清理拒绝边界。定向证据与后台线程退出异常分开记录；其它账本并发、完整wipe/热冷及目标环境继续开放。

- **延期子请求拒绝传播**：引用专题§2.10、依赖指南与触发运行手册同步原请求固定节点尝试、已取消等待的重扫、既有DAG失败/终态Outbox事务与暂停/旧尝试保护；保持JSON应用绑定与原生FK的证据边界，保留清理/恢复与目标环境未完成项。

- **Job等待恢复与原子取消**：引用专题§2.9和触发运行手册明确载荷身份先于readiness、原请求事务租户绑定、CANCELLED/REJECTED同事务及已准备实例保护；记录过期扫描、失败行隔离和真实PG双事务证据，保留原请求保留/清理、原生FK及完整恢复未完成项。

- **等待请求与原请求一致性**：引用专题§2.8逐关系记录Job依赖等待、Workflow容量等待和启动T1的身份、状态、事务及Mapper保护，运行手册同步冲突/幂等0行和恢复边界；保留原生FK、父请求保留期及完整Job恢复协议未完成项，不改变验收完成数。

- **Workflow父定义租户约束**：结构指南、引用专题§2.7与运维风险记录同步V293，区分配置强归属的数据库约束、草稿JOB弱引用及仍开放的请求/运行生命周期；初始结构CSV继续保留V291时点，不伪称最新catalog。

- **Workflow JOB 引用准入**：更新DAG设计与引用专题§2.6，区分草稿可编辑、显式启用、配置导入和根运行的检查责任，记录应用/数据库保证范围、定向首红/修复/回归及尚未关闭的父状态并发与受管图边界。

- **续跑位点归档与引用一致性**：V292增加热位点租户复合FK，归档固定父集合并持父/子锁、复制核对冷证据后清热子父；应用位点写入0行不再记成功。隔离fixture按原范围清子，保留期脚本以真实SQL错误在写前拒绝带位点候选；实际psql正反例与并发证据见[执行证据日志](plans/workflow-daily-integration-execution-log-2026-10-14.md)文末。两个显式租户wipe完整动态验收及整体发布仍开放。
- **数据库 P0 定向实施**：独立 Workflow 归档补齐节点 JOB 关联，删除前逐字段核对冷副本，覆盖冲突、复制失败回滚及幂等恢复；补齐叶子 RLS 的合法 HASH 同分区断言和新叶子创建/策略回滚与普通角色 CRUD 验证。11 类共 64 项局部检查通过，证据见[执行证据日志](plans/workflow-daily-integration-execution-log-2026-10-14.md)文末；pipeline_progress、完整并发/脚本生命周期及联合验收仍开放，不增加 R 项完成数。
- **应用引用守护与数据库约束对齐**：同步[数据库整改总方案 §3.2](plans/database-integrity-index-partition-remediation-2026-10-18.md)，补齐引用身份、空值/状态、删除归档、弱引用例外、全入口、双事务并发及错误契约验收；映射 DBSAFE-3 与既有 REF 条目，统一全新数据库部署边界。同步总方案、专题和 待办总表；仅完善文档，不变更代码或验收完成数。补充逐关系交付记录：列明应用/数据库/弱引用保证范围、父侧生命周期、剩余旁路及正例防回归证据；未闭环关系继续开放。REF-02 将 Outbox 两张子表纳入具体收口条件，要求应用写入口、数据库守护、归档和清理使用同一租户/父键身份及并发、错误和重试语义。
- **relatedFileId 补偿入口租户守护**：使用真实 PostgreSQL 验证补偿服务拒绝异租户文件引用，确认命令不落库且源文件不变；数据库外键未覆盖的冷热/父删除边界继续按弱引用生命周期方案治理。
- **Job dependency 上游租户外键**：V298为依赖边补 `(tenant_id, upstream_job_code)` `NO ACTION` 复合FK，保护直接SQL/V256旧字段同步路径；Console作业定义集成类15/15通过。应用依赖环校验和导入/初始化覆盖仍开放。
- **Job monitoring policy 租户外键**：V299把策略对Job的单列级联引用升级为租户复合级联FK；真实PG验证错租户写拒绝并保留原级联语义，作业定义集成类最终16/16通过。
- **数据库引用完整性盘点**：按实际 PostgreSQL 17.11 / V291 目录逐表核对176逻辑表及107分区子表，保留结构证据；新增[整改方案](plans/database-reference-integrity-remediation-2026-10-18.md)，分清需补复合约束、合理弱关联、替代校验与缺口。纳入总方案和 待办总表 的 `ALIGN-DB-REF`；仅完成审查与留档，不表示代码整改或动态验收完成。
- **应用层引用守护推进计划**：在[引用完整性方案 §2.2](plans/database-reference-integrity-remediation-2026-10-18.md)补充 RT-2/4/5/6 的实现顺序、负例/并发验收矩阵，并同步总方案与 待办总表；本次 Maven 定向测试未启动、Docker PostgreSQL 不可用，动态验收仍未执行。
- **索引与表分区独立审查**：新增[全表索引方案](plans/database-index-review-remediation-2026-10-18.md)与[分区生命周期方案](plans/database-partition-lifecycle-remediation-2026-10-18.md)，覆盖589逻辑索引、10父/107子和1,045子索引挂接；确认叶子直接授权与RLS缺口，记录扩展/清理/多库等整改。只读计划确认日期比较37→1规划分区；同步总方案、待办总表、验收入口及运维说明，未执行业务/数据库整改。

### 2026-10-17
- **Occurrence 超容量有界追平**：高频 Quartz 日程超过单轮枚举上限后，planner 缩短扫描窗，仅提交完整连续区间并在后续对账中从 coverage 续扫；新 tenant configuration revision 会重置旧 revision 的未来水位，避免跳过待重算区间。PostgreSQL 集成覆盖两轮 172,000+ fire 连续追平与未提交连接中断回滚；完整 Java 进程强杀、结算器同场对账和目标容量仍未验收。

### 2026-10-16
- **前后端 Skill 中文显示名**：为两仓全部项目 Skill 补齐中文 `display_name` 与 `short_description`，保留英文规范名用于 `$skill` 调用，并在两仓指南说明中文自然语言匹配边界。
- **改造方案、评审与治理结论留档规则**：明确 Agent 应主动更新对应权威方案、ADR、评审/审计、待办和验收文档，不依赖用户逐次提醒；评估建议与实施授权分开。
- **长任务检查点与观察者纠偏**：为多阶段、跨仓/跨轮次和高风险任务增加状态卡、关键边界检查点、独立只读复核及越界收敛规则；短任务不强制引入独立观察 Agent，用户目标和操作授权始终由用户指令决定。
- **需求调查与用户确认闸门**：统一区分需求澄清、问题根因调查、方案裁定和实施；列清需用户决定的业务/契约取舍、生产/共享环境写操作、破坏性动作和外部状态变更，并说明安全本地调查与常规实现不应反复询问。参考 Codex、GitHub Copilot 和 Claude Code 的公开指令与权限实践。
- **AGENTS 强化 Skill 调用规则**：要求每项任务先查使用指南，命中触发范围时读取并遵循完整 `SKILL.md`，选择一个总控和必要专项；明确用户点名 Skill 的使用要求，以及 Skill 不扩展操作授权。
- **后端测试治理路由补齐**：新增 `backend-testing-governance`，区分 Java 测试类/fixture/分层设计与验收执行、CI 门禁；明确真实数据库与 `JdbcTemplate` E2E 边界，并将后端架构方案和前端交互 UI 的 Skill 分工写入统一路由。
- **Skill 任务识别与授权流程统一**：两仓 Skill 指南统一“评估/审查、整改/实施、验证/验收、交付/状态变更”的识别顺序、总控与专项职责、外部动作授权边界和证据报告口径；前端指南引用后端共用协议，避免两套规则漂移。前端 Git/PR Skill 同步功能、Bug、Issue 与多 PR 依赖/冲突协调边界。
- **依赖等待恢复失败关闭**：原解码器会过滤损坏条目、接受旧字符串并对缺失日期重新计算。异常快照的 48 个入口组合先红（42 failures、6 errors），再统一保留等待并记录 `DEPENDENCY_SNAPSHOT_INVALID`；合法前一业务日及原解析失败原因保持冻结。真实 PostgreSQL 验证坏记录不建下游实例、保留原 JSON，同租户后续合法等待可恢复，重复扫描只建一实例；与资产/结果版本回归共 118/118、0 跳过。准入版本记录仍不代表业务处理器已按该版本读取。
- **资产结果版本映射**：真实 PostgreSQL 首先复现物化快照 `resultVersionId` 为空；SQL 构造映射补齐持久版本 ID，服务按稳定身份核对。资产/结果/readiness 54/54 与 Workflow 构造入口清理相关 68/68 通过；移除只供旧调用/测试使用的构造器，运行 Mapper 使用完整规范字段。
- **Java 字符串门禁枚举修复**：临时 Git 仓先复现文本块门禁读取已删除源码、漏掉未跟踪文件，以及结构化字符串门禁漏检新文件；修复只收敛枚举范围，不改违规判定或扩大抑制。已有自测入口新增正反例，显式文件与提交基线范围保持原语义。
- **治理、规约整改与系统问题整改分维度并排序**：治理 Skill 与项目工程审查分别输出治理矩阵、代码规约整改台账、系统问题整改台账和三维交叉映射；整合总方案新增统筹入口并链接唯一 待办总表 与专题依据；系统风险按影响定级，规范/治理规则调整默认后于代码规约整改，不能为减少存量违规先放宽标准。该文档映射不代表具体整改或验收已关闭。
- **治理与扫描 Skill 补全**：将调度改造的实例日期、依赖/Join、重放/补跑/跳批、告警投递和分区分片列入审查矩阵；补充大型迁移逐域追踪、扫描提速前后覆盖与耗时核验、E2E 使用 `JdbcTemplate` 的数据准备/回读边界。Mapper 公共方法五个及以上参数统一封装为单一具名参数对象，并同步基线、规约、Skill 与使用指南。
- **开发与运维总控 Skill**：新增 `developer-workflow` 路由本地开发、构建及 Docker/Compose 开发部署；新增严格只读的 `operations-analysis`，禁止执行部署、启停、迁移、环境写入、清理、压测和故障注入，并登记到 `AGENTS.md`、Skill 使用指南及文档索引。
- **提交/推送前 CI 预检**：`developer-workflow` 增加 AI 变更复核与 CI 门禁映射，组合代码审查、CI 治理和 Git/PR 专项；复用已有本地钩子结果，不默认重跑或启动重型测试，明确区分本地证据与远端 CI 状态。
- **多 PR 交付冲突预防**：`git-pr-workflow` 明确纳入功能、Bug 和 Issue 修复交付；新增相关 PR/分支盘点、共享路径及 API/DB/配置契约重叠检查、依赖图与合并顺序复核。Issue 修复不自动授权关闭 Issue。
- **SFTP 夹具字段与原子准备**：移除 bootstrap 中不被消费者读取的旧键转换；三个自有 SFTP 通道须全部存在、类型正确且提供规范的非空字符串字段。真实 PostgreSQL 先红 11 项中 10 失败，修复后 11/11、相关回归 49/49 与脚本测试 10/10 通过；部分更新故障证明整批回滚。实际准备入口执行成功，随后三个通道探针 HEALTHY；不替代完整 SIM 或 R34 的其它调用方验收。
- **资产缓存事务可见性**：完整新库 SIM 的业务脚本 28/28、严格数据 21/21 通过后，原始 WARN/ERROR 仍暴露一次被 HTTP 重试掩盖的 REPORT 500。真实 PostgreSQL 并发/回滚用例先复现外键错误，再改为提交后发布共享资产 ID；提交后缓存复用保留。结果版本/readiness 定向 48/48 通过，运行包更新和现场复验另记，不将旧包结果算作新修复验收。
- **分发恢复配置与仿真协议闭环**：实际 YAML 绑定先红，定位其覆盖六类默认探针导致 API 故障后无法自动恢复；移除重复默认值。MockServer 使用稳定 ID 装配 HEAD/GET 健康/POST 业务规则，Stage 14 先等真实健康快照，再核验持久化错误确为 500，禁止把 404 或缺规则当成预期故障通过。
- **SIM 生命周期收尾**：统一 harness 与独立场景的重启归属，恢复时等待健康；checkpoint 注入参数比较恢复并保留历史进度。新增选定阶段的可复验入口及 14 项正反例；运行验证按实际包与场景范围登记。
- **Workflow 幂等收口诊断**：CAS 未命中后读取持久状态区分相同终态、人工暂停和实际冲突；不改变状态推进或终态事件写入。

- **重试根因与启动复验**：186 项组件与 3166 项受影响单测（19 条件跳过），原失败现场连续 210 秒无任务复活或新增死信；Atomic 本地目标显式收紧、空白名单告警升级为需处理，固定提醒需同日志 local 上下文，严格启动 WARN 12/12 通过。完整 SIM 与运行后审计继续单独记录。

- 自动重试预算统一归属实例快照与 retry_schedule；最终死信不再重新获得自动预算，终态父执行拒绝原地复活，暂停保留在途 CLAIM 与后续恢复。
- 重放失败保留失败记账并回滚全部业务复位；修复重试派发回滚后使用错误前态导致 WAITING 无法收口的问题。
- SIM 故障渠道增加退出和下一轮启动清理，停止探测已停用或删除的渠道时仍保留故障历史。
- **连续性核对范围与协议文件归属**：ADR-041 与整合计划补齐冻结声明、报告范围/单位、差额记账和取证引用；计数结果区分匹配、差异与未验证，事件按节点执行身份去重，诊断日志在提交后记录。批次清单关闭后保留协议归属。定向 73/73（含 PostgreSQL 7/7）与 14 模块单测 5768 项（0 失败/错误、21 跳过）分层记证，严格 SIM/WARN 验收仍开放。
- **本地 Java 门禁的工作区覆盖**：生产判空/可读性覆盖未跟踪源码，判空扫描取消工具调用所在整行的漏检；临时 Git 仓回归与抑制扫描自测 24/24，修复真实违规并保留 PMD 29 项和 SQL 拼接 6 处的独立未完成清单，不扩大基线。
- **退役源码的抑制项扫描**：门禁枚举以工作区实际存在的 Java/YAML 文件为准，避免 Git 索引保留删除路径导致扫描崩溃；真实临时 Git fixture 验证删除文件不再读取、未跟踪文件仍被扫描、未登记抑制阻断且无抑制正常放行。
- **整合 SIM 与临时文件生命周期证据**：记录隔离库完整 SIM 28/28 业务脚本及仍失败的严格 WARN 审计；补充导入运行持锁、成功统一回收、失败保留取证、独立 JVM 强杀后清理的定向与真实 Worker 证据。节点连续性告警的数据范围/单位与冻结图缺口写入 I6 台账和 待办总表，保持联合验收开放。
- **关闭日 API 错误与 SIM 原请求验收**：Runbook 明确普通 API 关闭日冲突为 409 且事务回滚，保留定时 occurrence 拒绝与显式补跑边界；Stage 22 改为真实 Quartz 停顿产生原始待办，压力请求采用独立业务日并逐项验证同租户 Root/Job 成功。记录四个 PG 用例先红后绿、完整 Trigger 277 项、审批 E2E 两项及真实 HTTP 409 零写入，最终 SIM 复验另记。
- **新库验证的门禁补齐**：补齐未发布 V278/V280 的三个关键字段注释，测试命名/中文展示缺口由 122 清零；记录 88 项受影响及空库迁移验证、新建本地验收库的独立性与原库保留边界，不将开发验证记为发布演练。
- **I6 调度承接台账与新库首轮失败**：补日程/根身份、原审批快照及停用后 misfire 的基线—持久事实—消费者追踪，保留剩余联合验收；登记完整 SIM 中历史关闭日普通 API 错报 500 的失败及修复要求，关闭日准入规则保持严格。
- **完整停用恢复的真实业务证据**：修正 SIM 审批使用数字外键的标识错误；记录真实 Quartz misfire 在 Console 完整停用后经业务 requestId 审批执行成功、原日期/区间/版本不变及停用状态保持。用户再次确认 Workflow 停用不撤销已持久化的 misfire，恢复器应按原 occurrence 和审批策略继续处理，即使 Workflow 仍停用；完整自动 CATCH_UP 跨服务业务结果仍开放。
- **暂停与新接纳边界**：Runbook 明确事务行锁、请求/Outbox 接纳与首次 readiness 观察的串行关系，区分新请求停止与在途实例继续；记录真实 1→4 失败及未降低负载的验证要求。
- **Console 停用恢复请求契约**：记录 requestId 审批与原 misfire 待办的同事务关联及 V283 索引；真实 SIM 使用 Console API 完整停用后审批并验证未重新启用，分开本地 bypass 业务证据与授权验收。
- **补跑时间契约的下游核验**：Root 数据区间继续传递到 JOB 子实例，区分 Quartz 原计划与非 Quartz 接纳事件时刻；Runbook 和整合矩阵补充旧成功数据被区间守卫拒绝、定向 102 项及 E2E 两项证据，Worker 业务区间筛选和全量验收仍开放。

### 2026-10-15
- **完整停用的受限恢复与审批快照**：ADR-048、整合计划及 Trigger Runbook 明确 V281/V282 的原始载荷复用、持久 misfire 来源证明和禁止普通 CATCH_UP 绕过；验证矩阵分别记录两次先红、定向回归、V280 构建的真实 Stage 24/25 通过与最终新构建尚待验证的边界。
- **Workflow 槽位等待与请求状态边界**：V280 的 Orchestrator 持久等待保存原始请求，资源空闲后按租户恢复；审批后在实际建根运行前保持 PROCESSING。Trigger Runbook 记录三项静态/重启生效配置、恢复责任及验证限制。
- **调度暂停与既有 misfire 恢复**：按用户决策更新 ADR-048，`schedule_enabled=false` 停止新定时 fire，已登记 misfire 继续恢复；独立恢复目标绑定定义 ID，保留租户执行准入。Stage 24 改用管理 API 触发真实 Quartz misfire，并要求 Workflow/Job 最终成功，移除自动 pending fallback。定向数据库/Quartz 回归已记录，最终 SIM 仍待验收。
- **批量日结算校验配置变更后的 occurrence coverage**：结算只接受 `last_success_at` 不早于租户最近配置变更的 coverage；planner 按数据库配置更新时间重算，并在禁用/再启用时恢复仍与当前计划重合的未来 `SUPERSEDED` fire。V272 以不可变历史记录 supersede/reactivate 转换；PostgreSQL 测试验证延迟恢复、历史义务保留，以及重新启用后 occurrence 重新阻塞结算。首次开日、节假日 `SKIP` 义务和完整 Quartz→结算仍开放。
- **Occurrence 对账水位版本 fencing**：旧 Workflow schedule 扫描不能将未来 `PLANNED` occurrence 降级到旧版本，也不能覆盖较新 schedule version 的连续 coverage 水位；同版本重叠扫描只扩展水位。PostgreSQL 集成回归用双事务屏障验证新版本提交后旧扫描迟到写入仍不会回退，并由真实 Spring planner 注入 coverage 写失败验证 occurrence/watermark 同事务回滚。完整 Quartz 恢复矩阵仍未关闭。
- **跨日依赖结果版本身份与精确查询**：Workflow 跨日依赖输出新增 `resultVersionId`；`SPECIFIC_VERSION` 使用租户+business key+版本号精确 SQL，避免最近 50 条展示列表截断旧版本；消费策略、指定版本号和 scope 在定义校验及运行期失败关闭。真实 PostgreSQL 覆盖 51 个版本中精确读取第 1 版。业务 Worker/SDK 按版本 ID 读取及恢复链路尚未验收。
- **收紧 Workflow 整合方案的可执行门槛**：固定 I6 基线源码 SHA，增加生产者—持久化身份—消费者逐项台账和责任/R 场景映射；ADR-048 明确同图 DAG、跨运行 Job 结果依赖、上游 Workflow 整体成功依赖三种语义；D3 增加在途与外部副作用切换台账；D0/D4 明确 I6 与适用矩阵门槛，并要求目标环境填充容量/恢复指标。验证矩阵补充场景主行去重规则；本次仍是文档修订，未完成 I6 源码盘点、容量目标确认或业务改造。
- **补充 Workflow 改造对作业分区/分片的迁移验收**：覆盖分区数计划冻结时点、动态 fan-out、JobInstance 与节点身份、Worker 分区参数、配额统计、同 Job/date 多节点结果资产键、租户物理库路由、RLS/归档/表分区维护。现有机制可复用不代表配置快照、结果覆盖和跨日读取已验收；新增要求纳入 I6/R28/R33/R36，尚未执行相关验收。
- **将批量调度语义与跨域影响纳入 Workflow 总体整合门槛**：整合计划新增 `origin/main` 行为及生产者—持久层—消费者盘点，覆盖重放/补跑、跳批、Job/Workflow 依赖、身份幂等、终态事件、告警/SLA、查询归档血缘、API/SDK/脚本、权限配置、资源统计与运维恢复。发现承接差异须明确新规则并完成必要实现，不能只增加测试。验证矩阵新增 R25–R36，未关闭前禁止进入 D4/D5。同步登记 待办总表 I6/BATCH-SEMANTICS 和计划索引。此次只更新方案、矩阵与待办，尚未完成源码基线盘点或业务代码改造。

### 2026-10-14
- **文件束入口切换到 Workflow 根运行**：按显式 Job→受管 Workflow 关系解析目标并校验日历一致，TriggerRequest 持久化 workflow_definition_id 后调用 WorkflowRunLaunchService；保持 bundleFiles、requestId 与 FILE_GROUP 状态推进。真实 PostgreSQL 并发场景还发现首次 JOB 节点并发派发竞态，新增唯一键原子认领；文件束单测 17/17、并发集成 1/1 通过。其它预期身份统一和 Quartz 停机恢复仍未完成。
- **新模型结算围栏与空库迁移收敛**：新增 tenant/calendar/bizDate 事务围栏；开日、结算、预期登记与 Trigger 接纳共享锁，子 Job 继承根 Workflow 冻结日历，普通请求不能静默进入已关闭业务日。移除未发布的 V238/V242/V243/V244 旧数据转换迁移及专属测试。空库验证现为 268 migrations；真实 PostgreSQL 定向测试验证同日锁等待、关闭日拒绝普通请求和显式补跑。R11 双提交顺序、Quartz 停机恢复及配对前端仍未联合验收。
- **前端审查接入主线开发任务**：在[设计闭环复核](audit/design-closure-review-2026-10-14.md)补充九项前端/跨端缺陷，登记 待办总表 的 UI-SEAM-1–9，并接入 `feature/workflow-daily-integration` 的整合计划。保留源码逻辑复现、静态核对、类型检查通过及配对 OpenAPI 漂移失败的证据边界；本次仅转入记录和待办，未实施业务修复。
- **跨模块设计闭环复核归档**：新增[六项缺陷记录](./audit/design-closure-review-2026-10-14.md)，包含 PROCESS 分区清理误删的真实 PostgreSQL 临时表复现及其他五项静态调用链证据；登记 待办总表 的 SEAM-1–6、模块责任和验收条件。仅归档发现，未实施业务修复。
- **全新库整合范围与验证修订**：按用户确认以 [ADR-048](./architecture/adr/ADR-048-workflow-fresh-database-cutover.md)取代 ADR-047，取消旧系统兼容和旧库升级；完善单一入口、事务边界、日期/覆盖、结算竞态、停旧启新与首次业务写入后的恢复边界。新增 [R01–R24 验证矩阵](plans/workflow-daily-integration-execution-log-2026-10-14.md)，记录本轮 2 项 Trigger 失败及阻断空库测试的 testCompile 错误；本轮仅改文档，未宣称系统可用。
- **Workflow 与每日连续性隔离整合**：将契约 `2026-10-14.1` 收敛至 [ADR-047](./architecture/adr/ADR-047-workflow-scheduling-and-daily-obligations.md)，两来源方案引用共同决策；新增[整合计划](./plans/workflow-daily-integration-plan-2026-10-14.md)，记录固定来源快照、迁移重编号、共享字段合并、实际验证和未完成的运行/结算缺口。来源方案的历史测试不作为整合验收，暂停来源任务尚未实际执行。
- **Workflow 节点跳过归因与无根流程恢复**：节点运行和冷归档记录跳过原因类别及人工说明；rootless Workflow 人工跳过后沿冻结图继续派发后继节点。
- **无根组合 Workflow 并行节点身份**：子 Job 的 worker task payload 现在带上对应的 Workflow 节点编码；真实 PostgreSQL/Kafka/MinIO/Valkey 集成用例覆盖两个并行节点独立完成、Workflow 不提前终止并在最后一个分支完成后只生成一个 END。失败分支和重启恢复仍待验证。
- **Pipeline 写 API 退役阶段**：租户定义的 POST/PUT/启停返回 `STATE_CONFLICT`，列表/详情仍供历史查询；系统 Pipeline 概念、运行模型和观测不删除，按 Job 类型确定关联。配置包和初始化写路径仍待迁移。
- **Workflow 统一与系统 Pipeline 改造进行中**：新增公共固定 Pipeline 目录及 Job 类型映射；Worker 从注册阶段模板执行并写入系统 Pipeline code/version；Job 与 Workflow 响应包含显式关联 ID，新增 Job/复制/配置包导入事务中生成受管 `START→JOB→END` Workflow，并支持按 Job 编码筛选引用它的 Workflow。V236–V238 增加 Pipeline 历史身份、单作业关联并为存量非 WORKFLOW Job 回填默认 Workflow；不删除 Pipeline 模型或旧配置表。已有 PostgreSQL 集成验证覆盖全量迁移及带存量 Job 的回填。WF-1 尚缺类型/版本载荷核验、PROCESS 参数迁移和旧配置写路径退出；节点运行/统一 Launch/Trigger、legacy WORKFLOW 转换、前端完整联动和配置包退役仍未完成，不代表可部署切换。
- **Workflow 统一运行与系统 Pipeline 方案**：固定作业定义/工作流定义两个联动菜单、全流程一组 START/END，以及 Job 按类型选择代码内置 Pipeline 的目标契约；保留 Pipeline 执行/观测模型。当前系统目录、单 Job Workflow 关系、Job 类型 Pipeline 身份和部分前端双向定位已实现；组合根 Launch、旧关联/API/配置包转换及统一运行详情仍在实施，不代表可部署切换。
- **Workflow 调度 API 与历史快照**：Workflow create/update/detail 契约可读写调度元数据；V241 将调度字段同步到热/冷定义版本，旧快照保持未知值。V242 将旧 WORKFLOW wrapper schedule 迁入 Workflow；单作业 Workflow 的 Trigger 定义现从 Workflow 读取调度字段并携带 Workflow ID/code/version，同时保留 JobCode Launch 兼容目标。组合 Workflow 根 Launch 未完成，前端调度编辑暂不开放。
- **作业依赖日期对齐接入业务日历**：`PREVIOUS_BIZ_DAY` 现按下游作业绑定日历的显式 HOLIDAY/WORKDAY_OVERRIDE 和周末基线计算；第一次进入依赖等待时保存解析日期，等待恢复固定使用快照。未配置日历仍兼容周一至周五算法。
- **MANUAL_APPROVAL misfire 审批/过期状态收敛**：Trigger 每 30 秒通过 ShedLock 对账统一审批结果和 pending expiry；批准时收敛 pending/occurrence，拒绝或过期时只关闭仍为 ACCEPTED 的补跑请求，并把 occurrence 推到 `MISFIRE_SKIPPED`。三个持久化状态在单条 PostgreSQL statement 内完成 CAS 收敛，重扫幂等。
- **空批量日依赖预期调度连续覆盖区间**：Quartz occurrence 物化与当前调度版本覆盖区间在同一事务写入，重启后从最后成功位置续扫；超出枚举容量时不推进水位。空日结算验证 cutoff 落在每个启用 CRON/FIXED_RATE 定义的连续覆盖区间内，避免把停机缺口当作无预期作业。
- **空批量日人工确认结算**：CUTOFF 且实例数为零、没有跨日历或作业依赖等待请求的业务日可由 Console 管理员以 `SETTLE_EMPTY` 显式确认并结算，要求操作原因，服务端二次校验并从认证上下文记录操作者；自动结算仍需预期作业清单，零实例不会自动等同成功。
- **修复 Workflow WAIT 节点未进入 sensor 轮询**：派发服务过去把 WAIT 当成普通 TASK，节点停在 READY 并创建 worker 任务，SensorPollScheduler 却只扫描 RUNNING。现在专用路由只创建 RUNNING 节点运行记录；真实 PostgreSQL 测试覆盖工作流启动、完整文件组命中和 WAIT→END 推进，并断言未创建 worker task/partition。
- **Workflow WAIT 到真实 TASK 派发的事务故障注入**：真实 PostgreSQL trigger 在 TASK outbox 插入时抛错，验证 WAIT 成功状态、下游节点运行记录、任务、分区和 outbox 均回滚；撤销故障后再次探测恢复并只产生一套持久派发记录。真实状态机测试显式运行于 `REQUIRES_NEW`，避免手工构造执行器绕过 Spring 事务代理造成假阳性。
- **Workflow WAIT sensor 节点级并发认领和重建恢复**：逐节点独立事务重验节点仍为到期 RUNNING WAIT，再进入状态机；ShedLock 不再承担唯一并发正确性保证。真实 PostgreSQL 测试覆盖并发候选、派发失败回滚及新建轮询器实例从数据库恢复重试。
- **日切历史缺口部署前盘点流程**：将现有最多 90 天的只读历史缺口候选查询纳入部署前运行手册，明确人工核对历史日历规则的责任和限制；自动部署门禁与审批式历史回填仍未实现。
- **作业依赖结果版本与重跑语义**：依赖等待只认对齐业务日的最新 EFFECTIVE 版本；更新版本 PENDING 会阻断等待恢复；已启动下游不自动级联，修订消费需显式 replay。通过真实 PostgreSQL 集成回归验证，并将已启动普通作业缺少消费版本快照列为后续 lineage 缺口。
- **依赖与初始化文档漂移修复**：同步依赖运维手册中的跨日规则、节假日日历和人工 override 现状；补充 Trigger Reconciler 启动就绪时立即对账的测试证据，澄清 Quartz、批量日和作业实例的初始化边界。
- **多上游作业依赖兼容切片**：新增 `job_dependency` 关系和旧标量同步，Console API、定义表单和租户配置包 Excel 支持多个上游，Trigger 对同业务日 EFFECTIVE_RESULT 采用 AND readiness。该切片暂不覆盖跨日偏移及不同 trigger 类型策略；迁移后仍由旧字段提供单上游兼容投影。
- **Orchestrator 作业依赖等待恢复**：所有 LaunchRequest 入口在同日上游未达 EFFECTIVE_RESULT 时保存完整请求和依赖快照，由租户 RLS reconciler 重放原业务日请求；超时通过一次性告警提示，不自动取消等待。
- **作业依赖等待只读运维查询**：Console 作业定义页可查看 WAITING 下游、业务日、上游快照、阻塞原因、检查次数和超时告警时间；后端投影不泄露完整 LaunchRequest，且不提供绕过依赖的人工动作。
- **作业依赖等待超时告警**：超过可配置阈值后通过 CAS 只告警一次，WAITING 不取消、不跳过，Console 同步显示告警时间；告警阈值独立于执行完成 SLA。
- **日切 catch-up 积压可观测性**：新增最大剩余原始日期、落后日历数和扫描失败计数指标及 Prometheus 告警；使用无租户/日历标签的低基数 gauge，并保留完整扫描快照语义。
- **日切 catch-up 只读预览**：Console 可按租户/日历查看下轮原始日期扫描范围及游标来源；不执行补建，不覆盖游标锚点前历史缺口，也不承诺预览原始日期必然新建批量日。
- **日切 catch-up 暂停与恢复**：管理员可按租户/日历填写原因暂停或恢复自动历史补齐；RLS 控制表和不可变操作事件审计状态变化，暂停不影响当前日开启、依赖等待恢复或 backlog 观测。
- **日切持续运行闭环方案**：新增日历日、跨日依赖恢复、作业依赖、文件到达/Workflow 触发及运维观测的分阶段方案；明确停机跨日补齐边界与后续缺口。
- **跨日历依赖等待人工治理**：新增管理员等待列表及 RELEASE/SKIP 请求；动作、操作者、原因与请求时间持久化，由 Orchestrator reconciler 执行并写批量日审计，OpenAPI 和配对 Console 同步。
- **批量日原始日期扫描游标**：新增 `batch_day_open_cursor`，让有限批量 catch-up 在 holiday-roll 产生未来日期及依赖等待时仍能幂等续扫；表启用并强制租户 RLS。

### 2026-10-13
- **pre-push Maven 运行时与构建产物隔离**：Java 治理测试从 clean test 开始，治理测试与受影响模块 compile 均使用仓库 Maven Wrapper 并在各自的一次性 detached worktree 中运行，避免本机 Maven 版本差异、陈旧测试类或共享 `target` 竞态造成类缺失误报；临时目录仅由 `mktemp` 创建并按高风险操作治理登记，门禁仍保持阻断模式。
- **后端 Sim 可靠性场景组治理**：新增文件完整性、出站半写、数据库并发触发、Worker/依赖故障、故障隔离及恢复的覆盖矩阵；增加本地与每日 CI 共用的 Testcontainers 故障回归脚本，覆盖 manifest 重扫、对象丢失恢复与替换检测、到达组并发、checkpoint 续跑、NAS 发布、Kafka 熔断恢复、Outbox exactly-once 和消费者背压。区分单测/集成测试、标准业务 Sim 和 staging DR 证据，在 Sim、测试和 Runbook 索引登记场景组入口，不将本地结果宣称为真实灾备通过。
- **前后端周期治理 skill 总控**：新增 `cross-repo-governance-review`，以月度增量、季度存量、发布前、事故后和首次全量基线五种模式固定覆盖两仓 20 个治理领域；新增 Agent Skill 使用指南，重整总控审查、后端专项、组合示例与交付路由，防止遗漏规范退化、代码腐化、测试假绿和治理守卫自身失效。
- **前后端联合版本自动准备**：新增单一手动 workflow，校验双仓基线版本并按选择的 SemVer 级别创建同版本 Release PR；启用需配置最小权限 GitHub App，不自动合并、打 tag 或发布。
- **Entity / Service / Controller 债务清理**：将 10 个 Orchestrator 与 2 个 Console 查询投影、值对象和上下文迁出领域 `entity` 包；23 个 Controller Entity 请求/响应改用独立 DTO，序列化契约测试确认 JSON 字段保持不变；实体命名与 Controller Entity 暴露门禁改为零存量断言，并加入 Controller 直连持久层约束。OpenAPI 补齐上述内部端点与 DTO schema，配对 Console BFF 消费独立响应 record，修正 SDK/Console DTO 注释。
- **内部 OpenAPI 路径同步误报修正**：静态路径守卫识别无参 `@GetMapping` / `@PostMapping` 并映射到类级基路径，避免将 Console BFF 根路径误报为孤儿；保留精选 API 单向、log-only 的既有策略。
- **前后端联合版本约定**：正式版与 RC 在两个仓库使用相同 SemVer；普通 PR 只累计 `[Unreleased]`，不逐 PR 递增版本。联合 Release PR 按发布周期最高变更级别决定版本，固定前后端 SHA 与镜像 digest，禁止移动或复用已发布 tag，并明确 RC 冻结和失败补齐边界。
- **CI 门禁控制与输出统一**：共享执行器新增稳定分组及 `enforce`、`report`、`ignore` 三态，明确区分条件跳过、执行后仅报告和完全不执行；单门禁、分组、全局与总开关按固定优先级解析。状态行统一增加 `group`、`mode`，报告/忽略项继续要求 owner、基线和升级期限登记；移除各检查脚本散落的 `BATCH_CI_SKIP_*` 旁路，并补正反例自测与 CI Runbook。
- **Mapper 状态写入与分类治理**：全仓 MyBatis `UPDATE SET` 状态写入改为 Java 具名语义方法提供目标值和允许来源集合，SQL 保持参数化 CAS；新增 `MapperStatusWriteConventionTest` 阻止固定状态赋值回退。共享实例/工作流生命周期集合使用枚举派生值做精确 Mapper 对照，SLA、正式成功、dry-run 隔离和恢复候选等专项业务口径继续保留在 SQL 并由专项测试维护；未改变既有迁移、并发或统计语义。
- **MyBatis Mapper 参数治理口径**：在 `coding-conventions.md` §9.3 固化混合参数规则：简单 CRUD 保留少量具名参数，宽参数/重复查询条件/固定字段写入优先使用 Query 或 Param；固定状态转换保留具名语义，动态 Map 仅用于真实扩展边界。基线与漂移总账同步引用；历史 Mapper 按相邻改动分批治理。
- **前后端可读性治理审计**——新增 `docs/audit/code-readability-governance-2026-10-13.md`，逐项闭环权限树 i18n、重放状态参数、AI 结算模式、导航完整性、权限节点合法状态和 baseline 解析漂移；固化嵌套调用、多 `null`、字符串与设计抽象的自动门禁/人工评审边界。
- **增量调用可读性门禁**——前后端 AST 检查新增/修改生产代码中深层嵌套的方法/构造实参与返回表达式，排除简单 fluent 链与回调体；接入 PR/Full CI、本地前端 preflight 和 Java 治理测试，不改业务逻辑，也不一刀切移除 Builder。
- **参数合法状态与空值模式治理**：编码规约新增多个 nullable 参数、Builder 必填字段和参数对象合法状态约束；不同业务模式使用具名入口或明确类型，框架兼容空值在应用边界收敛。调用现场继续按 §1.4 的语义阅读成本审查，不按括号数量机械改写。

### 2026-10-12
- **数据库表目录漂移守护**：新增表必须登记到数据库结构指南，删除既有目录表项也会被 PR/Full CI 拦截；补齐 V214–V232 新增表的目录职责与迁移链接，并标注配置计划中已由 V234 落地的撤销字段历史结论。
- **前后端约定与 CI 周期复核入口**：总账按业务组合语义、产品工作流、测试代表性、模块职责、租户安全、配置生命周期、文档可信度、守卫有效性、性能和恢复闭环列出人工/AI 复扫动作；配对前端增加专项清单，本轮静态核查证据单列日期化审计快照。区分月度增量、季度抽样及上线/变更触发，不把门禁绿色等同于目标环境验证。
- **静态分析治理入口与 Sonar 事实口径**：新增统一治理矩阵，区分 Sonar、CodeQL、SpotBugs、PMD、IDE inspection 与安全扫描的触发、门禁及证据边界；suppression 守护扩展至 SpotBugs、`//NOSONAR` 和生产 YAML，并禁止类级 SQL 注入规则抑制。记录安全敏感例外复核与未完成的逐项债务治理，不把历史扫描快照作为当前结论。
- **静态分析治理后续复核**：合并 PR #1226 后，修正空值边界、配置包映射和场景投影问题，删除确认未使用的成员并补回归测试；本地 65 项定向测试、Spotless 和标准增量 Sonar 检查通过，变更行 0 issue/0 hotspot，30 天新代码周期的 S2259 从 18 降至 0。该结果不等同于后续 PR CI 或全量 Quality Gate。
- **ADR-041 对账阻断策略校正**：作业显式启用笔数或金额对账后，缺少声明依据或超过金额容差均阻断交付；容差缺省按零处理。此运行策略取代 ADR 正文中历史的“默认告警、渐进上线”建议，未启用对账的作业不受影响。

### 2026-10-11
- **租户配置与 Console 用户旅程纳入 待办总表**：统一登记配置简化主线、阶段 4 发布门槛和可独立排期的旁支事项；为 SQL 校验误报、安全分类、SecretVersion、Loki、容量、公平性和多副本恢复标注下一步与前置条件，并将明确越界项保留为条件暂缓/范围护栏。
- **租户作业配置阶段验收状态归一**：在主计划增加阶段 0–4 状态矩阵，区分已记录的实现/定向验证与正式阶段签收；阶段 0 基线报告明确为历史快照，避免把旧发现误认为当前待办。后续阶段证据集中维护于主计划，不复制成多份重复审计。
- **租户配置改造范围与运行期语义澄清**：方案明确共 5 个实施阶段；A–F 是可回滚交付切片，不是额外阶段。运行中允许维护配置；执行/重试参数固定在实例已有参数快照，监控策略动态影响现存实例后续告警判定。移除“监控策略实例快照”和“缓存版本不一致拒绝 Launch”的过时目标，并将未证实的模板/Pipeline 漂移、Excel 语义扫描扩张、Loki 日志链路等放入旁支台账，按复现/风险升级，不扩建通用快照或校验框架。

### 2026-10-10
- **前后端 CI 定时触发治理**：新增统一定时策略文档，保留安全情报、低频工具链漂移和有变更才执行的验证；移除后端 staging E2E 与 SDK 契约/真栈 E2E 的每日空跑，将 SDK 真栈改为相关 main 路径触发并保留手动入口。同步校准两仓 CI Runbook、E2E 策略和测试入口；登记 daily SIM 与前端镜像仍按日历日期而非 commit SHA 对齐的漏验风险，后续需改为成功验证 SHA 覆盖判定。
- **租户配置模板按场景生成**：Console 主下载操作改为先选作业场景，再生成仅包含相关业务 Sheet/列的空白工作簿；新增 SCHEDULE 场景承载业务日历、批次窗口和业务 SLA 字段，ALL 不包含物理资源分配或平台运行阈值。旧全量模板、样例模板入口保留兼容。
- **渠道凭据与环境 endpoint 不跨环境传播**：JSON Config Sync/Job Bundle 与 Excel 导出不回传渠道凭据和 endpoint；跨租户复制保留渠道业务定义但不复制这两项环境值，目标已有值由 MERGE 保留。真实 PostgreSQL + HTTP 集成测试验证 Excel 导出为空且回导后数据库原值不变，复制服务单测验证目标 init 请求不含来源凭据。其他动态 JSON 敏感字段仍需单独审计。
- **租户配置包 Apply 权限与平台资源隔离**：租户管理员可应用本租户业务配置；服务端拒绝配置包中的资源队列行、物理队列/Worker 路由和平台运行阈值，平台管理员保留旧全量包处理能力。Job、Pipeline、Workflow REST 写路径均由服务端阻止租户设置或变更平台物理路由；Workflow 全图更新省略字段时保留现有平台分组。相关权限/HTTP/PG 测试已补充；批量初始化及其他可达写路径仍待审计。
- **租户作业配置改造阶段 0 开工**：锁定后端与配对前端 `main` 基线，记录 12 个 Sheet/170 列、场景示例未裁剪 schema、配置包 apply 与 Job REST 权限边界、子集合替换语义和待确认决议；阶段 0 未关闭前不改 schema 或路由。
- **Console 产品用户旅程改造**：新增以四类现有 RBAC 角色为基础的计划，并开始阶段 1：运行中实例取消改为明确的请求语义；批次日重放提交绑定 5 分钟、租户范围和单次执行的预览凭证，候选/影响快照变化时要求重新预览；提交结果与凭证关联，使同一请求 24 小时内安全重试可恢复原会话。当前仍未完成角色化浏览器验收或全阶段验收。
- **测试配置事实来源治理**：将跨模块重复的测试 Flyway 路径和后台轮询/治理默认项收敛到 `batch-test-support`；新增共享配置重复扫描与自测，接入 PR、Full Gate 和本地 pre-push。Java 测试的场景覆盖值仍保持局部。
- **测试 fixture 与配置来源约定**：在 `coding-conventions.md` §14.8 固化领域事实来源、共享测试配置和 `batch-test-support` 的范围；要求契约测试保留独立预期值，并区分模拟、容器与真实环境证据，防止配置重复和同源断言漏检漂移。
- **验收脚本配置来源守卫**：扩展运行配置门禁，要求后端验收脚本从公共环境配置读取平台服务端口；保留脚本专属的验收端口和场景参数，不将业务样例或独立契约预期纳入硬编码拦截。门禁目录补齐全部分类的拦截/放行示例及快速失败与失败汇总边界。

### 2026-10-08
- **CI 与评估文档现状校准**：逐项对照 GitHub Actions workflow、Ruleset、回归脚本和目录索引，修正 PR/main/nightly 的门禁职责、触发条件及超时口径；明确 `staging-gate` 只运行定时/手动 E2E 与 Java 治理，不部署 staging、不执行负载测试或巡检。将本地可选部署/容量验证与 CI 实际执行分开；更正评估报告日期、过期 PR 合并状态和历史容量结论，区分设计覆盖、代码实现、测试与生产验证证据。
- **评估报告证据分层规范**：文档治理规范与技能要求评估、审计和审查报告注明日期、代码基线、范围、方法及证据，并区分设计覆盖、代码实现、自动化测试和目标环境验证，避免历史结论被误读为当前能力。
- **风险分层测试先行约定**：核心业务行为、状态机、幂等并发、调度时间边界、租户隔离和 API/SDK 契约优先先定义验收测试；按风险选择单测、真实数据库集成或消息/调度集成，不要求文档、格式和机械变更强制 TDD。
- **AI 开发与 CI 门禁协作约定**：精简 `AGENTS.md` 的工作前置要求，补充按范围读取上下文、最小完整改动、行为导向测试、门禁失败根因诊断及精准修正规则；扩展 `ci-governance` 技能，要求门禁调整覆盖正反例与增量/全量路径，禁止为求通过而放宽检查。
- **批量分布式调度领域技能**：新增 `batch-scheduling-engineering`，固化业务日与时区、Trigger 语义、DB/Outbox/Kafka/Worker 状态闭环、并发恢复、容量背压及证据分层的设计/开发/评估检查，并路由到既有专项技能。
- **项目级工程审查与维护技能**：新增 `project-engineering-review`，将当前权威文档、审计/评估索引和归档审查材料的使用方式固化为可复用流程；历史材料仅用于风险模式和复发线索，当前结论必须回到代码、配置、门禁及本轮验证证据核实，并路由到既有专项技能。
- **分析文档状态与权威入口校准**：当前待办统一指向 `analysis/todo-master.md`，硬化事项由 `hardening-backlog.md` 维护；已过期的深度分析、修复报告、能力差距和行业对标文档明确为历史快照。更新文档治理规则和索引，避免将历史缺口重新视为当前问题；同步校准系统职责范围、配置基线、typed-contract 状态和 P0/P1 历史快照标识。更新 SDK 协议与指南的实现状态、心跳提示、租约回收、认证失败及配置时序校验描述；SDK E2E 门禁文档对齐五语言真实 Orchestrator workflow 和非 required 边界；测试覆盖矩阵改为历史核查口径。修订批量日、PG 故障、Kafka rebalance、Outbox 与补偿 Runbook 的接口、恢复和数据操作边界，移除人工删 ShedLock 和直接改写运行态/补偿状态的步骤，并对照 mapper 修正批量日指标 SQL。分区表 Runbook 改为只读检查与生产迁移边界，明确 Flyway V172/V173 是结构事实源、`partition-migration` SQL 仅用于演练；备份/PITR 文档区分恢复目标与真实环境证据。批量日优化设计中的旧能力表、验收表和缺口路线标注为 2026-05 历史快照。校准 ADR 索引和过期阶段状态；SIM 证据改指向最新可确认完整记录，并注明其代码基线及较晚无摘要目录不构成通过证据。
- **Java 多行结构化字符串约定与增量门禁**：SQL、JSON、XML、YAML、CSV、PEM、INI、properties、Lua、Shell 和 Markdown 等固定模板优先使用 text block；新增门禁只拦相对基线新增的结构化拼接，保留协议签名、动态文本和生成式内容例外。
- **Java 嵌套调用可读性约定**：编码规约 §1.4 扩展到构造器、builder 和普通方法调用的实参与返回表达式；按阅读成本识别应提取的局部业务值，并明确保持求值顺序、副作用和异常语义。短小直观的表达式、声明式配置及测试 fixture 可保留 inline，不按嵌套数量机械改写。
- **Java 设计表达改进方案**：阶段 0–5 完成生产/测试装配分离、SDK 与 verifier 内部类型化、任务结果分支及依赖内聚；同步调用关系、资源所有权、本地定向验证与兼容裁定。状态为 LocalImplemented，CI Full Gate、隔离 sim 与性能证据仍单独待验收，不影响常驻运行环境。

### 2026-10-07
- **依赖治理改为季度集中处理**：Dependabot 仅保留依赖解析配置并禁止自动版本 PR，仓库级安全自动修复 PR 同步关闭；季度任务只生成多生态 artifact 与 Actions Summary，由维护者需要时建立一张人工 PR，并保留紧急漏洞例外。CI 工具改用 npm/uv 锁文件，镜像固定 tag + digest，供应链输入不再只靠可变版本号。
- **开源工程与供应链治理基线**：新增私密漏洞报告、仓库保护、依赖更新、Action SHA 固定、Scorecard、轻量 BEP 和生产就绪评审的统一规范；稳定安全模型集中记录资产与信任边界，避免专项审计重复建立漂移模型。单维护者阶段保留 PR + required checks，不伪造双人审批；第二位维护者加入后再提升 Code Owner 审批。
- **CI 门禁耗时治理**：PR 单元测试改为按模块边界保守路由，拆分 Worker/Console 长尾并以稳定 `unit-it-b2` 聚合 required context；静态门禁拆为 policy、供应链和 Java quality 三路并行并保留 `static-checks` 聚合名称；PR CodeQL 使用 Java no-build 与默认查询，main/定时保持手工全量构建和扩展查询；Full/Staging E2E 根据最新 Surefire 实测从四片重排为六片，非测试 job 不再准备 Testcontainers 镜像缓存，并登记 P50/P90 验收和回退标准。
- **CI 与测试质量治理**：外部 GitHub Actions 全量固定到提交 SHA；必需门禁取消全局失败重跑，flaky 测试改为带 Issue、责任人和到期日的独立隔离；软门禁增加统一登记和升级期限；PR/Full Gate 增加 80% 变更行覆盖率，定时 Full Gate 对两个核心状态机执行 PIT，并生成最近 30 次 Full Gate 与当前测试结果的质量趋势报告。
- **固定契约与协议值治理**：新增 JCON-1/2/3 守卫，分别保护 Controller/Application Service 返回类型、确认范围的 enum code 和同类协议键复用；动态 Map 以精确方法签名登记，存量违规基线为空，不以全局禁用字符串或消除全部 S1192 为目标。同步 PR/Full Gate/local 路径、脚本自测和治理计划。
- **技术异常与就绪探测边界收口**：Orchestrator 应用层通过 `TechnicalFailureClassificationPort` 消费归一化失败类别，通过 `PersistenceConflictDetectionPort` 判断唯一约束冲突，JDBC / Spring DAO / HTTP 异常识别下沉到各自 infrastructure adapter；Trigger 通过 `UpstreamReadinessPort` 使用上游就绪查询，保持既有 HTTP fail-closed 语义而不直接依赖实现类。结果版本 CAS 冲突统一返回 `STATE_CONFLICT`，不再泄漏 Spring DAO 异常。
- **测试约定统一（编码规约 §14.4 / §14.5 收紧）**：测试方法名只接受 `shouldXxx_whenYyy` 或 `方法名_条件_预期结果` 两种形状（禁 `testXxx` / `test1` / `test_xxx` / `xxx_test`）；每个含测试方法的类必须有**类级**、每个测试方法必须有**方法级中文** `@DisplayName`。新增 `scripts/ci/check-test-conventions.py`，接入 PR Gate / Full Gate / 本地 pre-commit，按 `docs/governance/test-conventions-baseline.txt` 只拦**新增**缺口；全仓存量按模块分批收敛完毕，基线清零。
- **ADR-029 测试方法名引用同步**：`ConfigDriftGuardTest` 的两个测试方法随上述命名统一改名，ADR-029 内引用同步更新；历史归档文档保持原样。

### 2026-10-05
- **Java 异常日志治理收紧**：预期 fallback、重试和吞异常统一输出脱敏、单行、限长摘要；未预期故障将 `Throwable` 交由 SLF4J 记录完整堆栈。Java 日志门禁新增原始 `getMessage()` / `toString()` 拦截及扫描器自测，SDK 保持 ADR-035 独立依赖边界。
- **核心术语模型校准与漂移守护**：按当前 Java enum、运行表关联和主链实现校正 glossary、core-model、状态机、pipeline/workflow 边界和运维文档，拆分 schedule_type 与 trigger_type，恢复普通作业树和工作流树的真实关系，明确 retry/rerun/recover/compensate 边界；早期 DDL 设计稿降级为历史逻辑基线，现行 schema 统一以 Flyway 和数据库 catalog 为准；新增 `check-terminology-doc-sync.py` 并接入 PR / Full Gate，阻断核心状态和类型值表再次漂移。

### 2026-10-03
- **运行时治理 profile 扩展**：四环境治理基线从 PG/Kafka/Redis/MinIO 扩展到文件通道、Worker Report Outbox、Quota/ShedLock、读副本、业务分片、Quartz、观测和外部端点；新增只读 `inspect-runtime-governance.sh`，生产 profile 强制 host key、egress allowlist、TLS 等 fail-close 基线。
- **五类 Worker 压测文档口径**：补齐 Import / Export / Dispatch / Process / Atomic 的 1w / 10w 权威命令矩阵和验收留档模板，明确四类业务 worker 与 Atomic 控制面容量画像不可横向混比，未实跑结果不得写成上线容量承诺。
- **生产保留治理计划入口**：新增 `plan-production-retention.sh` 和只读 PostgreSQL 计划 SQL，覆盖 archive_policy 缺口、终态运行数据候选量、Kafka topic retention、对象存储 lifecycle 和 Redis TTL 抽样；接入 `inspect-all.sh` 与生产容量治理门禁，明确只输出计划项，不执行生产数据清理。
- **生产容量治理入口**：新增生产容量与存储增长治理 runbook、只读巡检脚本、独立 ops toolbox 镜像入口和 CI 自动化守护，覆盖 PostgreSQL 热表/保留、Kafka topic retention、对象存储 lifecycle 和压测清理边界；支持 PostgreSQL / Kafka / 对象存储分域开关、阈值和严格模式，明确生产应用运行时不依赖 Python / `psql` / Kafka CLI / `mc` / `redis-cli`，本地压测清理不得复用为生产数据清理。
- **工程化借鉴清单固化**：工程成熟度路线图补充后端契约链、数据库巡检、可观测性定位字段、批处理 SLO、防误操作、主干保护、本地重建和 PR 变更影响清单，作为后续治理 PR 的长期判断口径。
- **SLO / SLI 目录治理门禁**：新增 `check-slo-sli-catalog.py`，在文档变更时校验 SLO / SLI 目录、Runbook 入口、应用治理文档、工程成熟度路线和 Prometheus/Helm 告警规则入口，避免核心业务指标口径漂移。
- **SLO / SLI 目录入口**：新增批量调度平台 SLO / SLI 目录，将调度准点率、批次日完成率、运行积压、Outbox、Kafka lag、文件到达、重试恢复、Worker 心跳、readiness 和数据库迁移一致性映射到信号源、告警和 Runbook。
- **工程成熟度路线图入口**：新增当前工程成熟度路线图，将 Java 服务边界、API 契约、数据库治理、批处理可靠性、CI/发布、运维灾备和配对前端协作收敛为长期治理入口；历史成熟度评估和历史 P0/P1/P2 方案继续保留为背景证据。
- **数据库结构治理资产门禁**：新增 `check-schema-governance-assets.py`，在脚本或文档变更时校验 schema governance 巡检脚本、只读 SQL 文件、设计文档和 SQL 使用场景说明同步，避免数据库治理入口漂移。
- **数据库结构治理入口**：新增表、索引、分区和归档治理文档，补充只读 schema governance 检查入口；明确本地低使用索引只能作为候选证据，DROP 必须结合 staging/生产统计、查询计划和回滚窗口。
- **SQL 资产治理口径**：补充运维、巡检和治理 SQL 的目录边界与门禁清单；Shell 新增 SQL 必须抽到独立 SQL 文件，避免绕过 SQL/config boundary 守护。

### 2026-10-02
- **生产部署目标架构收敛**：Compose CD 路线补充当前两节点生产基线、硬件起步规格、Kubernetes + GitOps + 数据平面 HA 最终拓扑、统一 Release Manifest 发布图与演进触发条件；总待办改为引用部署领域权威清单，避免重复状态源；2026-05-22 CI/CD follow-up 明确降级为历史资料，GitOps backlog 改指当前 roadmap。
- **Windows 专用脚本清理**：移除根目录 `mvnw.cmd`，保留 Linux/WSL2 的 `./mvnw` 作为 Maven Wrapper 入口；项目结构同步移除已不存在的 PowerShell/Windows 脚本目录声明。


> 本文件只记录 **docs/agent-baseline.md 编码规范条款及其对应架构权威约束** 的变化（命名约定、版本策略、领域字典、模块边界、架构硬约束、ADR 状态等文档自身内容变动）。
>
> Feature 完成、bug 修复、运维操作、临时数据动作等项目演进信息**不要**写到这里——那些以 git commit + PR 描述 + 对应模块文档（`docs/architecture/*.md`、`docs/runbook/*.md`、`docs/analysis/*.md`）为权威记录。
>
> 按日期倒序，使用绝对日期（`YYYY-MM-DD`）。

### 2026-10-01
- **ADR-011 幂等边界补强**：Console 写请求幂等在 Redis 短暂不可用时增加数据库完成态兜底，ADR 同步明确 Redis 仍承担短期 in-flight 保护，数据库记录承担完成态 replay 与恢复边界。
- **统一文档站发布过滤**：新增 `docs/.docsignore`，将技术试验、测试数据和规模统计保留在 Git 中但排除出发布站与搜索索引；现行架构、API、设计、测试、SDK、运维、合规、工程规范及其可追溯证据继续发布。
- **当前待办与 CI 证据收口**：待办总表 对齐已落地的 AI 流式取消、前端会话恢复和降级联测，结构化来源引用继续保留为真实缺口；CI Action 专题同步 Hadolint 3.5.0、SBOM Action 0.24.3、Docker Bake v7 及已通过的 PR/Full Gate 证据，镜像 workflow 未实跑部分继续单列。
- **Console AI 控制面入口更新**：ADR-045 的只读、非主链边界不变；对话入口统一为 SSE `/api/console/ai/chat/stream`，移除旧 JSON 入口引用。

### 2026-09-30
- **Java 构造器注入与 Lombok 访问器边界**：生产依赖统一走构造器注入，唯一构造器省略冗余 `@Autowired`，多构造器必须显式指定 Spring 注入入口；Lombok 生成访问器不得与同语义手写样板重复，派生值、别名、校验和框架回调保留显式实现。

### 2026-09-28
- **项目结构与运行系统边界校准**：`project-structure.md` 更新实际顶层资产、Console 分层、Worker 固定阶段与插件边界、Flyway 迁移版本和生成目录边界；明确生产主路径是 Linux 容器 / Kubernetes，Windows 仅推荐 WSL2 + Docker Desktop 开发形态，暂不承诺 Windows Server 原生进程部署。对象存储口径同步为“S3 兼容对象存储，本地默认 MinIO”，避免把本地实现误写成生产抽象。
- **ADR-045 Console AI provider 边界扩展**：Console AI 增加 `openai-compatible` 聊天 provider,用于 DeepSeek、千问、智谱、Kimi、MiniMax 或私有兼容代理；不为每家厂商引入独立 SDK。聊天端点与 RAG embedding 配置分离，兼容模式禁止自动跨 Provider failover，避免 prompt/context 被静默发送到未授权服务。

### 2026-09-27
- **ADR-032 四角色运行时边界收紧**：控制台正式角色固定为 `ROLE_ADMIN`、`ROLE_AUDITOR`、`ROLE_TENANT_ADMIN`、`ROLE_TENANT_USER`；旧 `ROLE_USER` 仅由 V213 数据迁移转换，JWT、账号 API、菜单和运行时鉴权不再保留兼容分支。

### 2026-09-25
- **开源多人协作下的 main 红线**：`full-ci-gate` 新增 `main-failure-triage` job，在 main 核心门禁失败后自动标记关联 PR 并评论处理要求；CI 文档明确 PR gate 只是合入门禁，main 最新 full-gate 才是发布门禁，并建议启用 merge queue 降低多人并发合并后主干变红的风险。
- **本地门禁增量/全量边界**：`pre-commit` 中 Java 日志治理、可读性约定、文本块格式、抑制项注册表、`Map/List/Set.of` 空值风险、MyBatis Mapper XML 与 Shell Linux 可移植性改为只扫描暂存命中文件；CI 保持无参全量扫描。仓库级文档、配置、功能开关、Helm 环境变量、依赖、LOC、安全白名单、changelog 和运行时对齐检查继续按域触发全量执行，避免跨文件漂移漏检。
- **每日仿真与严格数据验证**：新增基于北京时间当天代码变更判定的 GitHub Actions nightly，串行运行 `sim-harness all` 和 BE-ACC step 5(strict real-data verification)；MinIO 初始化 sidecar 改复用锁定的服务镜像内 `mc`，移除不可用的独立 mc 镜像依赖。
- **CI 检测结果格式统一**：每日变更检测和 SDK release breaking-change gate 统一使用共享状态/错误码/skip 原因格式；release tag 拉取失败改为显式失败，不再误判为无历史版本。
- **提交前门禁按变更域扩展**：Shell 变更增加 Linux 可移植性检查；文档变更检查代码文档路径引用；`.env`、Maven POM 和 Helm 变更分别执行 shell 安全、模块依赖边界和生产 overlay 安全检查。
- **SDK 运行时版本守护边界**：后端门禁只读取后端仓库内的声明；前端仓库独立运行 Node 版本矩阵，只有本地同时检出配对仓库时才由后端脚本交叉核对，避免 CI 隐含依赖相邻 checkout。
- **Spring Boot 基线补丁升级**：将工程固定框架基线同步至 Spring Boot 4.1.1；版本细节由根 POM BOM 统一管理。
- **Java 日志与异常输出规范**：服务/测试统一使用 SLF4J/Logback 或 JUnit `TestReporter`，禁止直接标准输出和 `printStackTrace()`；未预期故障将 Throwable 交由日志框架记录，预期 fallback 使用 `SwallowedExceptionLogger`，周期重试避免重复整栈。唯一标准输出例外为 `security-scan` CLI，并由 Java 日志治理门禁限定。

### 2026-09-24
- **ADR-035 Java SDK HTTP 实现边界**：核心 SDK 继续保持 Spring-free，允许以 OkHttp 5 作为内部控制面 HTTP 实现以获得可验证的 IPv4/IPv6 Happy Eyeballs；OkHttp 类型不得暴露到公共 API，SDK 发布物继续遵守 `< 2 MB` 约束，平台内部服务发现与网络策略不随之改变。
- **业务数据源 RLS 账号边界**：Worker 业务数据源默认使用 `batch_business_writer`；应用启动和健康检查必须拒绝 SUPERUSER / BYPASSRLS 账号。目标环境仍须由 DBA 核验运行账号不是业务表 owner，仓库默认值和本地测试不能替代该证据。
- **当前待办证据口径**：待办总表 不再维护易失真的本地/外部事项汇总数字；完成状态必须指向代码、测试或门禁，staging/生产验收继续单列为外部阻塞，历史覆盖快照不得用作当前测试数量。

### 2026-09-23
- **ADR-013 观测信号与业务关联边界**：业务 `trace_id` 继续承担持久化精确检索，W3C `traceparent` / `tracestate` 只作为现有 Outbox 消息的可选传输元数据，不参与业务状态、幂等和租户语义；OTLP 只承载 traces/logs，metrics 保持 Prometheus 拉取单一主通道。

### 2026-09-21
- **ADR-032 精确角色授权**：Console 菜单项和分组可声明 `authorities` 白名单，用于表达 AUDITOR、TENANT_USER 等无法由单调 `VIEWER / TENANT_ADMIN / ADMIN` 层级准确描述的能力；精确白名单优先，未配置时继续按 `minRole` 回退，分组默认由过滤后仍有可见子项决定是否展示。

### 2026-09-14
- **ADR-027/ADR-042 重任务边界落地**：资源画像只负责把任务路由到稳定 Worker 池，Kubernetes 继续负责节点与 Pod 调度；`workerPoolCode` 与具体 `workerCode` 实例身份分离，专用池仅消费自己的 direct topic。平台以 PostgreSQL 事务锁实施全局活跃作业硬上限，以租户/队列并发、共享 QPS、Worker 负载和 Dispatch 渠道健康构成统一准入链；生产不得关闭全局硬上限。明确仍不把 WAITING 描述成无限队列，也不以本地队列替代 Kafka、不自研 Kubernetes Scheduler；WAITING 存储硬上限和任务派发 Kafka lag gate 继续作为 ADR-042 独立增强。
- **重任务容量承诺口径**：并行任务以墙钟跨度计算 records/s 与 MB/s，累计任务耗时仅用于估算资源成本；上线承诺必须同时给出数据量、批量窗口、p95、失败率、PG WAL/IO、Kafka lag 和 Worker 饱和度证据，控制面 tasks/s 不得直接外推重任务 SLA。

### 2026-09-13
- **MyBatis 生成键列约束**：所有 PostgreSQL `useGeneratedKeys` 插入必须显式声明 `keyColumn="id"`，禁止 JDBC 退化为 `RETURNING *` 后回传并解码整行 JSONB/运行快照；PR、Full Gate 和本地完整回归共用同一静态守护。
- **容量画像环境可比性约束**：P2 压测由单点负载判断改为连续稳定采样，并记录负载发生器硬件/JDK与实际容器集合签名；8 核环境允许 `load1 <= 20` 执行稳定性或过载取证，但仅 `load1 <= 6` 的轮次具备标准基线可比性；入口稳定短缺时不再等待完整终态超时。
- **ADR-013 OTLP 总开关语义校正**：`MANAGEMENT_OPENTELEMETRY_ENABLED` 控制 traces 和 logs exporter，metrics 固定由 Prometheus 拉取；修正平台观测自动配置顺序，确保 `ObservationRegistry` 就绪后再挂载 `@Observed` 与 Logback OTLP bridge；关闭时不得残留后台 Collector 连接，生产仍由 Helm overlay 显式开启。
- **门禁按需执行**：`pr-gate` 的 required Job 保持每个 PR 上报状态，内部按 Java、数据库、脚本、文档、配置、API 和 CI 文件域执行对应步骤；项目级 pre-commit 同步增加暂存区空白、Spotless、ShellCheck、actionlint、文档结构、脚本登记和仓库卫生轻量守护。
- **文档权威入口与结构门禁**：为 audit / backlog / governance / spike / standards / verifications 补齐目录索引，将旧版 `architecture-truth` 完整正文归档为带日期快照，当前路径只保留权威来源导航；新增文档结构 CI，阻断失效相对链接、缺失关键目录索引和权威入口回退为历史正文。
- **部署目录治理对齐**：项目结构说明统一以根级 `docker-compose*.yml` 作为本地 Compose 入口、`deploy/docker/` 作为镜像及应用/测试/观测编排目录；CODEOWNERS 同步保护真实部署路径，移除不存在的 `/docker/` 规则。
- **守护自身防漂移**：模块依赖检查正式接入 PR/full gate；新增 ShellCheck warning 零容忍、脚本登记、仓库卫生和 changelog 同步守护；文档结构检查覆盖图片、锚点、未版本化目标与子目录索引；Zizmor 从两个文件扩展为全 workflow/composite action 扫描。删除无法在 CI 使用的 `.env.prod` 对账脚本和与 Quartz-only 冲突的旧 cron 禁令脚本。

### 2026-09-12
- **构建边界与测试基础设施拆分**：共享测试代码从 `batch-common` 的 tests classifier 拆入独立 `batch-test-support` 模块，业务模块仅以 test scope 引用；生产 JAR/镜像构建可使用 `maven.test.skip=true` 跳过测试源码编译，CI 测试门禁仍使用 `-DskipTests` 或实际执行测试。Docker 构建按单服务依赖闭包与整套镜像共享 reactor 两种模式运行，保持运行时模块边界不变。

### 2026-09-11
- **ADR-020/026 实现状态校准**：整批量日 dry-run 已基于 replay session/entry 落地，不扩展正式 batch-day 唯一身份；明确控制面 Outbox 保留、业务副作用 Outbox 禁止，功能默认关闭且须经 staging 零副作用验收后启用。

### 2026-08-03
- **ADR-033 调度器边界校正**：明确 Hashed Wheel 方案已撤回，当前生产调度基线为 Quartz；只有达到明确的容量或时序门槛才重新评估时间轮。若重新评估，时间轮核心必须采用成熟开源实现（例如 Netty `HashedWheelTimer`），不得在 BFS 内自行实现核心调度算法；BFS 只负责业务语义适配、持久化、幂等、租户隔离、故障转移和可观测性。
- **Controller 响应边界澄清**：`CommonResponse<T>` 仅约束 `batch-console-api` 对外 Console REST API；服务间 `/internal/**` 保留登记的 DTO / Map 协议，避免文档规则误导内部接口改包络。
- **有界上下文门禁启用**：`BoundedContextDependencyArchTest` 从完全跳过改为 1841 条历史依赖基线的 ratchet 门禁；跨域依赖不得继续增加，降到 0 后再切换严格隔离规则。
- **有界上下文治理计划落地**：新增 [`bounded-context-migration-plan-2026-08-03.md`](plans/bounded-context-migration-plan-2026-08-03.md)，先生成逐类依赖清单并按只读聚合、写路径、包结构分阶段治理。
- **有界上下文 Phase 1**：将无业务状态的 `ConsoleQuerySupport` 与租户解析 Port 移入 `shared.query`，跨域依赖从 1841 降至 1480，ratchet 同步下调。
- **有界上下文 Phase 2**：将通用 `SimpleOptionView` 提取到 `shared.view`，将集群诊断投影 `ShedLockView` / `DeliveryStatusCountView` 收回 `ops.view.cluster`，同步 MyBatis 映射和测试引用；跨域依赖从 1480 降至 1464，ratchet 同步下调。
- **有界上下文 Phase 3**：将纯实时事件载荷 `ConsoleRealtimeDomainEvent` 提取到 `shared.event`，保留 observability 的发布器与 SSE/Redis 桥接基础设施；跨域依赖从 1464 降至 1449，ratchet 同步下调。
- **有界上下文 Phase 4**：Ops 侧只依赖 `TenantIdResolver` / `TenantScopeResolver` Port，`ConsoleTenantGuard` 仍为唯一实现，保持租户安全语义不变；跨域依赖从 1449 降至 1374，ratchet 同步下调。
- **有界上下文 Phase 5**：notification 的租户感知 Service 改依赖 `TenantIdResolver`，实时 Controller 保持原注入以避免 API 门禁误报；跨域依赖从 1374 降至 1357，ratchet 同步下调。
- **有界上下文 Phase 6**：file 的文件服务和查询服务改依赖 `TenantIdResolver`，实时 Controller 保持原注入以避免 API 门禁误报；跨域依赖从 1357 降至 1329，ratchet 同步下调。
- **有界上下文 Phase 7**：job 的定义、日历、窗口、Bundle 和自服务改依赖 `TenantIdResolver`，Controller 保持原注入以避免 API 门禁误报；跨域依赖从 1329 降至 1295，ratchet 同步下调。
- **有界上下文 Phase 8**：workflow 查询服务改依赖 `TenantIdResolver`，实时 Controller 保持原注入以避免 API 门禁误报；跨域依赖从 1295 降至 1293，ratchet 同步下调。
- **有界上下文 Phase 9**：audit 查询和 observability 查询/实时流改依赖 `TenantIdResolver`，保持租户、聚合和 SSE 语义不变；跨域依赖从 1293 降至 1266，ratchet 同步下调。
- **有界上下文 Phase 10**：将无状态横切审计声明 `AuditAction` 移至 `shared.audit`，由各领域 Controller 复用，`AuditAspect` 仍归 audit context；HTTP、鉴权、审计事务和租户解析语义不变，跨域依赖从 1266 降至 1213，ratchet 同步下调。
- **有界上下文 Phase 11**：将租户作用域非空断言 `TenantScope` 移至 `shared.query`，保留 `FORBIDDEN error.tenant.context_missing` fail-fast 契约；跨域依赖从 1213 降至 1204，ratchet 同步下调。
- **有界上下文 Phase 12**：将不可变认证身份载荷 `ConsolePrincipal` 移至 `shared.security`，认证过滤器、JWT、授权策略和租户守卫仍归 rbac；认证字段和权限语义不变，跨域依赖从 1204 降至 1196，ratchet 同步下调。
- **有界上下文 Phase 13**：新增顶层应用端口 `ConsoleOpsQueryPort`，由 Ops 查询服务实现，observability 聚合门面不再直接依赖 Ops 基础设施类；查询、分页、SQL 和租户语义不变，跨域依赖从 1196 降至 1181，ratchet 同步下调。
- **有界上下文 Phase 14**：新增顶层应用端口 `ConsoleRealtimeEventPort`，业务服务不再直接依赖 observability 的实时发布器；Spring 事件、游标和 SSE/Redis bridge 实现归 observability，事件语义不变，跨域依赖从 1181 降至 1145，ratchet 同步下调。
- **有界上下文 Phase 15**：新增顶层应用端口 `ConsoleRealtimeSubscriptionPort`，各领域 SSE Controller 不再直接依赖 observability 的 Hub；连接生命周期、心跳、回放和 Redis 语义不变，跨域依赖从 1145 降至 1120，ratchet 同步下调。
- **有界上下文 Phase 16**：将跨多个上下文复用的只读响应 DTO 移入 `shared.view`，将跨 Job/Ops 使用的补跑审批命令移入 `shared.command`；JSON、REST、SQL、分页和租户语义不变，跨域依赖从 1120 降至 974，ratchet 同步下调。
- **有界上下文 Phase 17**：将编排器代理和触发器代理提升为顶层应用端口，报表导出复用编排器查询端口；HTTP 适配器、下游熔断、缓存和实时刷新语义不变，跨域依赖从 974 降至 927，ratchet 同步下调。
- **有界上下文 Phase 18**：将跨 Job、治理和 Ops 使用的命令请求 DTO 移入 `shared.command`，保持请求字段、校验和 REST 协议不变；跨域依赖从 927 降至 893，ratchet 同步下调。
- **有界上下文 Phase 19**：将编排器和触发器内部 HTTP Client 适配器移入 `shared.client`，调用方不再依赖 Ops 基础设施实现；认证、熔断、错误映射和下游协议不变，`file -> ops` 依赖归零，跨域依赖从 893 降至 875，ratchet 同步下调。
- **有界上下文 Phase 20**：新增 `ConsoleJobOperationsPort`，Job 的审批、补偿、恢复和触发服务改依赖应用端口；审批客户端、内部 HTTP、实时事件和事务实现仍由 Ops 持有，`job -> ops` 依赖归零，跨域依赖从 875 降至 708，ratchet 同步下调。
- **有界上下文 Phase 21**：将跨 Job、File、Workflow、Audit、Notification 和 Governance 的只读查询总门面提升到 `application.observability`，聚合 REST Controller 提升到顶层 `web`；查询、租户、分页、JSON 和路由语义不变，跨域依赖从 708 降至 372，ratchet 同步下调。
- **有界上下文 Phase 22**：将 Ops 只读查询服务和聚合 Mapper 提升到 `application.ops`，保留 Ops 自有查询与各领域只读投影语义；跨域依赖从 372 降至 199，ratchet 同步下调。
- **有界上下文 Phase 23**：将只读 AI 诊断工具提升到 `application.audit`，保持工具、租户绑定、查询和集群诊断契约不变；跨域依赖从 199 降至 145，ratchet 同步下调。
- **有界上下文 Phase 24**：各领域 Controller 改依赖 `TenantIdResolver`，不再直接依赖 RBAC 具体租户守卫；租户解析、全局角色和 fail-close 语义不变，跨域依赖从 145 降至 84。
- **有界上下文 Phase 25**：将租户 provisioning、readiness 和 meta 查询应用服务提升到 `application.rbac`，保留认证、授权、租户校验和查询语义，跨域依赖从 84 降至 59，ratchet 同步下调。
- **有界上下文 Phase 26**：将 File、Job 和 Workflow 共用的 `EnabledPatchRequest` 移至 `shared.command`，保持字段、校验和 REST 契约不变，跨域依赖从 59 降至 50，ratchet 同步下调。
- **有界上下文 Phase 27**：将 SSE ticket 和系统参数应用服务提升到 `application.observability`，保留 Redis 一次性消费、角色绑定、缓存、租户校验和 REST 语义，跨域依赖从 50 降至 29，ratchet 同步下调。
- **有界上下文 Phase 28**：运维摘要实时流改依赖应用层订阅端口，Workflow DAG 校验通过最小 Job 引用端口访问 Job 类型；保留 SSE、拓扑、缓存和租户语义，跨域依赖从 29 降至 0，门禁切换为严格 0 断言。

### 2026-07-23
- **docs/agent-baseline.md §模块 / 架构硬约束同步**：正式移除 Wheel 调度器运行时、配置和依赖，Trigger 统一使用 Quartz JDBC JobStore；相关历史设计保留为 `Superseded` 记录，不得把历史方案误当成当前实现。

### 2026-07-09
- **docs/agent-baseline.md §构建 改为统一走 Maven Wrapper(`./mvnw`)**:仓库新增 Maven Wrapper 3.3.4(`only-script` 模式,固化 Maven 3.9.16),7 个 CI workflow 的 `mvn` 调用全部切 `./mvnw`,消除 runner 预装 Maven 版本漂移;对齐配对仓库 file-batch-processor 的既有实践。本地系统 mvn(enforcer 要求 ≥3.9.0)仍可用,但版本一致性以 wrapper 为准。`scripts/ci/*.sh` 内的 mvn 调用暂未切换(后续跟进)。

### 2026-06-29
- **docs/agent-baseline.md §模块 边界表述澄清**：把开头的"9 模块 Maven multi-module"改为"根 Maven reactor 9 个 module path + 平台运行时固定 10 个逻辑模块"，避免把 Maven 聚合路径数、worker 子模块数、SDK 三件套与运行时服务边界混在一起。明确 `sdk/java/{core,spring,testkit}` 已纳入根 reactor，但属于 ADR-035 SDK 发布 / 测试 / Spring 适配模块，不属于平台运行时固定 10 模块；Go / Python / Rust / TypeScript SDK 仍是独立语言工具链。

### 2026-06-23
- **docs/agent-baseline.md §文档与术语治理**：全仓文档统一模块、领域和运行时术语，修正架构真相、ADR 索引、API 契约及待办索引中的漂移、重复和口语化表述；权威定义以 `docs/architecture/`、`docs/design/` 和 `docs/agent-baseline.md` 为准。
- **docs/agent-baseline.md §模块边界**：六类 Worker 统一收敛到 `batch-worker/` 父目录下管理，根 reactor、CI、脚本和文档中的模块路径必须保持一致；Worker 之间按业务职责隔离，不得通过目录调整改变运行时边界。

### 2026-06-22
- **docs/agent-baseline.md §分支用途**：Citus 分布式轨道停止开发并降为只读参考，唯一常驻开发分支为 `main`；不得从 `citus` 向 `main` 合并，相关实验资产保留在文档和脚本中。
- **docs/agent-baseline.md §模块边界**：Worker 模块目录层级调整为统一的 `batch-worker/` 父目录结构，并同步约束 Maven、CI 和本地脚本引用，避免路径别名和模块清单分叉。

### 2026-06-14
- **docs/agent-baseline.md §分支用途 改写:`citus` 分支冻结为只读参考**。原"2 条常驻活分支(main + citus 并排活跃轨道,定期 main→citus 同步)"改为"唯一常驻活分支 = main;citus 冻结(reference-only,停止同步,不再开发)"。决策依据:多租峰值流量单机压测(`docs/verifications/multitenant-peak-single-node-ceiling-2026-06-13.md`)实测瓶颈在控制面分层并发(launch 消费 + worker 认领,已修 20→62/s),**PG 写有 10-15× 余量、零锁争用 → Citus 解决的是未来才有的写墙,当前非杠杆**;且 biz 分区先于 biz 分片、真要上有 Azure 托管 Citus 路径 B。citus 降级为"时间点 POC + 薄保险",快照 tag `citus-poc-2026-06-14`;耐久学习资产在 `docs/{backlog,analysis,runbook,design}` + `scripts/db/citus/01-distribute.sql`,不在活分支。新增**解冻流程**(重审 main delta Citus 正确性 + 重跑 distribute + 重跑 sim)。`citus → main` 永不合(一直如此,不变)。main 的「新多租大表复合 PK 前瞻」规则继续生效以压低将来解冻成本。

### 2026-06-10
- **docs/agent-baseline.md §架构硬约束 新增「UNIQUE = upsert 幂等契约关键约束」**:全仓 56 处 `ON CONFLICT` 把幂等承重在全局 UNIQUE 上,改任何 UNIQUE 列集(分区/分片/重建/迁移)= 语义变更而非运维操作,动手前必须 `grep 'on conflict'` 全量核对 + 幂等语义评审。背景:2026-06-10 分区脚本实跑,分区键被迫进 UNIQUE 打破 `ON CONFLICT (tenant_id,event_key)`,orchestrator outbox 写入全失败、主链中断后回滚(PR #448)。此前该假设是隐性的——本条款将其显式化为权威约束。
- **docs/agent-baseline.md §多租隔离 新增「新表 PK 前瞻」**:新建多租大表 PK 一律复合 `(tenant_id, id)`(或含分区键),禁单列 `id` PK。理由:Citus 可行性实扫确认存量单列主键会提高未来分片迁移成本；单机容量测量见 [多租户峰值实测](verifications/multitenant-peak-single-node-ceiling-2026-06-13.md)。小字典/配置/系统表豁免。存量表不因未来分片可能性预先迁移。

### 2026-06-07
- **docs/agent-baseline.md §多租隔离**：明确租户子表可以在满足父表租户约束、外键/查询链路绑定和审计覆盖的前提下采用继承租户上下文的例外；例外必须登记，不能据此放宽业务入口的 `tenant_id` 校验。

### 2026-06-06
- **docs/agent-baseline.md §测试命名**：集成测试类统一使用 `*IntegrationTest` 命名；`*IT` 仅作为历史兼容例外，并需在代码或文档中说明原因，避免测试发现规则和仓库命名约定分裂。

### 2026-06-02
- **docs/agent-baseline.md §Java 编码细则**：补齐全限定类名（FQN）使用边界，生产代码和普通测试不得以内联 FQN 绕过 import 规范；仅保留规范明确的框架、冲突消解或测试隔离例外。

### 2026-06-01
- **docs/agent-baseline.md §Java 编码细则 #3 添测试豁免**:`@Autowired` field 注入除了原有的 `@Lazy self` AOP workaround 例外,新增第二类豁免 — `@SpringBootTest` IT 测试。理由:全仓 IT 测继承 `AbstractIntegrationTest` 走 Spring 测试惯例,77 处 `@Autowired private Foo foo;` 已是事实标准,Spring `@SpringBootTest` 下构造器注入需要额外 ParameterResolver 协调且生态不偏好。本规则只豁免 IT 测试,生产代码继续严格执行构造器注入。最近 2 天扫到 17 处看似违反实为这条豁免覆盖,不予迁移。

### 2026-05-21
- **ADR-032 控制台 4 角色 RBAC 重设计 落地**:`ROLE_CONFIG_ADMIN` 合并升级为 `ROLE_ADMIN`(V149 自动迁移),新增 `ROLE_TENANT_ADMIN`(本租户管理员,租户自服务发放员工)。新矩阵:平台 ADMIN/AUDITOR × 租户 TENANT_ADMIN/TENANT_USER。`ConsoleUserAccountService` 增 4 层守卫(Service 强制注入 tenantId / 跨租户拒绝 / 角色越授拒绝)。`canSwitchTenant` 收敛为 ADMIN+AUDITOR,TENANT_ADMIN 绑定自己租户。详见 `docs/architecture/adr/ADR-032-four-role-rbac-redesign.md`。
- **docs/agent-baseline.md §测试约定 新增**:扫 454 单测 + 23 IT(最近 3 天 diff)归纳已成事实的统一项 + 新代码标准:JUnit5 + AssertJ + Mockito 三件套已 100% 统一(无 JUnit4 / Hamcrest / EasyMock 混入);新单测一律 `@ExtendWith(MockitoExtension.class)` 声明式 mock 初始化(避免命令式 `openMocks`);方法命名首选 `shouldX_whenY()`,接受现存 `xxx_when_yyy()` 下划线风格;集成测必须 `extends AbstractIntegrationTest` 复用 Testcontainers base;`@DisplayName` / `@Nested` / AAA 注释推荐但不强制。**不做大规模 rename**(跟平行会话冲突风险高),只锁约定收敛。
- **`docs/coding-conventions.md` §1 新增子节 1.1「调用方约束(inline build 提取)」**:docs/agent-baseline.md §Java 编码细则 #2「方法参数 ≤ 6」长期只覆盖签名,调用现场 `f(X.builder().a()...build())` 长链让"参数臃肿从签名搬到调用处"的隐患由 `PositionalArgsConventionTest` 拦白名单 51 个类型,但 return 位置和非白名单类型一直靠 review 隐性把关。本次沉淀判定线为 chain 长度表(≤3 单行禁提取 / 4-6 单行 fluent 禁提取 / 7-9 看场景 / ≥10 必须提取),并明确豁免(SDK args / 短工厂方法 / 声明式注册 / test fixture)。配套治理基线落 commit `76582aef`(11 处 return chain≥10)。守护边界:`PositionalArgsConventionTest` 不变(继续只拦白名单方法实参 inline build),return 位置因每项目语义不同,靠 review 按判定线手工把关。

### 2026-05-20
- **agent-baseline.md §Java 编码细则补 quick-ref 表**(116 → 128 行):上一轮瘦身把太多规则下沉到 `docs/coding-conventions.md`,但部分自动化 agent 只加载基线文档 → 下沉的规则不会自动遵守(实际见到 FQN / 构造器注入 / CommonResponse 包装等高频违反)。本次把**最常被违的 10 条**改成 10 行表格回放(每条 1 行 + 反例片段),细则仍指针化到 `docs/coding-conventions.md`。同时把时区 / 编码 2 条"禁用"红线从分散段落合并到 §Java 编码细则末尾,统一一处可扫。
- **docs/agent-baseline.md 整体瘦身**(337 → 116 行,-65%):按 Anthropic docs/agent-baseline.md 最佳实践重构 —— 本文件只装「不能从代码推断的约束」+「高频违反的红线」+「关键路径指针」,其余细节(详细规则表 / 反例 / 完整字典清单 / ADR 三阶段优先级表)下沉到 `docs/coding-conventions.md` / `docs/architecture/` / `docs/runbook/` / `docs/design/` 子文档。新增 §模块 / §构建 顶部 2 节(原先缺失关键运行环境信息)。**没有规范变化**,仅收纳位置调整 —— 所有规则的权威源仍是各对应 `docs/*` 子文档(本文件相应章节末以「详见 …」指引)。

### 2026-05-16
- **docs/agent-baseline.md §模块边界**:`batch-config-defaults` 从固定模块列表中**移除**(ADR-029 修订版反向重构,业界主流不为单个 yml 单建模块)。共享配置基线 `batch-defaults.yml` 回到 `batch-common/src/main/resources/`,由 `ConfigDriftGuardTest` 守护 classpath 存在性 + OWNED_KEYS 漂移。9 模块 pom 全部移除显式 dep,reactor 不再含 `batch-config-defaults`。

### 2026-05-15
- **docs/agent-baseline.md §模块边界**：补 `batch-config-defaults` 到固定模块列表（ADR-029 新增的 resources-only 共享配置基线模块，R2 已落地但 docs/agent-baseline.md 漏更）。R4-P1-10 修复。

### 2026-05-07
- **docs/agent-baseline.md §版本管理重写**：从"默认 1.0.0 非 SNAPSHOT"改为完整 SemVer 2.0.0 + `${revision}` 模型；约定 `MAJOR.MINOR.PATCH[-PRERELEASE]` / `-SNAPSHOT` 是 main 分支默认形态 / git tag 用 annotated `v<version>` / 描述性 tag 与版本 tag 共存。新增 [`docs/runbook/releasing.md`](runbook/releasing.md) 落地完整 release flow（标准 / hotfix / RC / patch / Maven 命令速查 / SemVer 判定提问 / FAQ）。明确**不抄 Spring Cloud Release Train / CalVer**：单 repo 单 PR 单部署 → 9 模块共 `${revision}` 已是主流；BOM 模块也不引入。当前 GA = `v1.0.0` @ commit `525e60f0`，main 默认 `1.1.0-SNAPSHOT`。
- **docs/agent-baseline.md 新增 §ADR 实施范围纪律（防越界）**：固化系统定位"批量运行控制面 + 文件 / 任务交付闭环"，**不**扩张为数据治理 / K8s scheduler / 合规审计平台；列三阶段优先级（P0 ADR-012/023/025；P1 ADR-021/022/026；P2 ADR-024/027 暂缓）；列 4 个最高越界风险 ADR（021/022/026/027）的判定提问 + 一句话越界红线；PR 评审硬规则要求实施方答判定提问 + 引用「不做清单」。当前入口为 [系统职责范围](architecture/system-scope-boundary.md) 与各 ADR 范围章节。
- **docs/agent-baseline.md §archive 冷表对齐**：覆盖范围由 "14 张" 修正为 17 张（V108 加 result_version；V110 加 batch_day_replay_session + batch_day_replay_entry）；新增 V116 forensic_export_log / V118 data_quality_rule / V118 data_quality_check 暂未入 `ArchiveSchemaDriftCheck.ARCHIVED_TABLES` 的事实说明（运维域 + 时间点决定是否归档）。

### 2026-05-04
- **docs/agent-baseline.md §时区策略**：控制台 `ConsoleQuerySupport.parseFlexibleInstant*` 与 `BatchTimezoneProvider.defaultZone()` 对齐，删除「可保留 `ZoneId.systemDefault()`」豁免表述；实现上为解析方法增加 `ZoneId` 参数，`ConsoleJobQueryService` / `ConsoleOpsQueryService` 注入 provider 传入默认区。
- **docs/agent-baseline.md §时区策略 / §字符编码 + 运维样例 env**：`.env.example` 以 **`BATCH_TIMEZONE_DEFAULT_ZONE`** 为唯一时区变量（`docker-compose` 的 `TZ`/`PGTZ` 从该变量插值，兼容显式 `TZ=`）；**`BATCH_LOCALE`** 为进程/中间件 locale 唯一变量；本地 `start-all.sh`/`restart.sh` 导出 `TZ`←`BATCH_TIMEZONE`、`LANG`/`LC_ALL`←`BATCH_LOCALE`；`.env.prod` / `check-env-prod-sync` 白名单同步。

### 2026-05-03
- **docs/agent-baseline.md 新增 4 条硬约束 + V82-V85 schema 落地（PG schema 审计 2026-05-03 收尾）**：
  - **§多租隔离**：所有业务表必须含 `tenant_id`，所有 UNIQUE/PRIMARY 约束必须含 `tenant_id`（4 张系统表豁免：`batch_runtime_default_parameter` / `step_registry` / `shedlock` / `biz_table_schema`）。配套 V84/V85 给 `workflow_node` / `workflow_edge` 加 `tenant_id` 列 + 改唯一约束 + 索引；同 PR 同步 entity / mapper.xml / 4 个 production callers / 4 个 test seed。
  - **§archive 冷表对齐**：`ArchiveSchemaDriftCheck` 启动期双向 diff 14 张归档对照表，差异即 fail-fast；任何 `ALTER TABLE batch.* ADD COLUMN` 必须同 PR 补 archive 镜像。
  - **§异步事件路由政策**：三张异步表（`outbox_event` / `event_outbox_retry` / `trigger_outbox_event`）职责边界固化，禁止相互复用，禁止新建第 4 张同义表；新事件类型按决策树选型。配套：`docs/architecture/event-routing-policy.md`。
  - **§Pipeline vs Workflow vs Job 边界**：三套体系职责切分清楚，禁止 UNION 跨表查询，pipeline_instance 只读，workflow_run 支持人工干预，job 是调度最小单元。配套：`docs/design/pipeline-vs-workflow-definition.md`。
  - 配套：V82 `job_step_instance.uk_job_step_instance_task` 加 tenant_id（纯约束变更）；V83 `trigger_outbox_event` UNIQUE INDEX → CONSTRAINT（对齐 SQL 标准）；新增 `docs/design/status-state-machines.md` 汇总 13 个状态机；审计报告 `docs/analysis/pg-schema-audit-2026-05-03.md`（13 维评分卡 + P0/P1/P2 + 修复草案）。
- **docs/agent-baseline.md 配置开关规范移除 `batch.trigger.async-launch.enabled`**（ADR-010 异步链路固化）：同步 HTTP 桥（`HttpOrchestratorTriggerAdapter`、`OrchestratorTriggerAdapter` 接口、`TriggerForwardRetryScheduler`）已删除，异步路径成为唯一链路，开关下线。docs/agent-baseline.md "配置开关规范" 段落更新为"ADR-010 trigger 异步链路（已固化，无开关）"。

### 2026-05-02
- **全平台移除 Spring Data JDBC + docs/agent-baseline.md 架构硬约束同步**：所有业务模块（含 `batch-orchestrator`）禁止 `spring-boot-starter-data-jdbc` 与 `@EnableJdbcRepositories`；orchestrator 删除 `WorkerRegistryJdbcConfiguration` 及实体上 SDJ 映射注解，配置表与运行态一律 MyBatis；E2E 入口去掉 JDBC 仓库扫描；CI `check-dependency-boundaries.py` 将 orchestrator 纳入禁止 data-jdbc 列表。ADR-001 改为「仅 MyBatis + JdbcTemplate」。**追加**：docs/agent-baseline.md 明确 `domain/entity` 统一 `*Entity`、禁止 `*Record` 栈分工与同表双写；README / `docs/coding-conventions.md` §9 / `docs/design/tech-stack-and-principles.md` / `docs/architecture/architecture-truth.md` / `docs/agent-baseline.md` §7 / `docs/architecture/project-structure.md` / `scripts/ci/README.md` / `docs/design/README.md` / `docs/design/capability-assessment.md` / `docs/runbook/production-capacity-governance.md` / `docs/compliance/THIRD-PARTY-LICENSES.md` / 根 `CHANGELOG.md` 与 `docs/changelog.md` 历史条勘误等文档同步剔除双 ORM 与 `*Record` 规约。

### 2026-05-01
- **docs/agent-baseline.md §方法参数约束 追加"调用方约束"子节**（V6-P2-POSITIONAL-ARGS 治理方案 v3）。第一阶段"方法参数 ≥7 必须封装"落地后，参数臃肿从方法签名搬到 `new XxxParam(a,b,...,n)` inline 调用，main 遗留 61 处反例（① 方法签名 argc=7 共 7 处 / ② inline argc>6 共 54 处）。新增 2 条规约 + 2 条豁免：(1) 调用方按构造参数数 `argc` 分档治理——`argc>6` 必须 `@Builder` + 提取引用变量 + 默认值不显式 set；`argc≤6` **不约束**（业界无依据：Effective Java / Google Style / Oracle Conventions 都未禁止 `f(new Foo(a,b,c,d,e,f))`）。(2) 加 `@Builder` 时**禁止降级**到"仅提取引用"——class 隐式空参用 `@NoArgsConstructor` + `@AllArgsConstructor` 三连或 `@Tolerate` 注解回退，不破坏反射构造路径（Jackson / MyBatis / Spring `@ModelAttribute`）；Spring Data JDBC entity / `@Entity` / `@Table` 持久化类一律不加 `@Builder`。(3) **豁免 1**：声明式注册类（`*Registry` / `*SchemaRegistry` / Spring `@Configuration` 列表 / `List.of(new Foo(...))` 等）的 inline new 是业界鼓励的可读写法，不算反例。(4) **豁免 2**：**Spring Data JDBC / JPA `@Modifying @Query` 接口方法多 `@Param`** 是框架契约（`:paramName` 命名参数解析依赖位置 `@Param`，bean property 引用未原生支持），保留多 `@Param` 形式即可；MyBatis mapper 可封装（原生支持 `#{p.field}`），但不强制。配套：`docs/coding-conventions.md` v3 治理方案 + `PositionalArgsConventionTest` 守护测试白名单方式拦回潮 + hardening-backlog `V6-P2-POSITIONAL-ARGS` 索引同步。

### 2026-04-30
- **`batch.trigger.async-launch.enabled` 默认从 `false` 切换为 `true`**（docs/agent-baseline.md "配置开关规范" 同步）。新部署默认走 ADR-010 trigger → outbox → Kafka → orchestrator 异步链路，不再走同步 HTTP 桥。配套：`DefaultTriggerService.java` `@Value` fallback 改 `true`；trigger / orchestrator 5 处 `@ConditionalOnProperty` 加 `matchIfMissing=true`；`deploy/docker/compose/app.yml` trigger 服务加 `BATCH_KAFKA_BOOTSTRAP_SERVERS=kafka:29092` env + `depends_on: kafka`；`.env.local` / `.env.example` / `init-kafka-topics.sh` 默认 `KAFKA_TOPICS` 加 `batch.trigger.launch.v1`。**回退路径**：显式 `BATCH_TRIGGER_ASYNC_LAUNCH_ENABLED=false` 重启 trigger + orchestrator（必须两侧一致）。**容器 smoke 发现的关键 bug**：原 docker-compose trigger 段没有 `BATCH_KAFKA_BOOTSTRAP_SERVERS` env，trigger 用 batch-defaults.yml fallback `localhost:19092` 在容器网络里连不到 Kafka — 已修复。
- **docs/agent-baseline.md 加 i18n 错误码规范**：业务异常一律走 `BizException.of(ResultCode.XXX, "error.<scope>.<reason>", args...)`，旧 literal 构造器 `new BizException(code, message)` 仅 Guard 等工具类签名豁免；key 命名 `error.<scope>.<reason>` 全小写 snake_case；占位符 `{0}`/`{1}` 与 args 顺序一一对应；双语强制（`messages.properties` + `messages_zh_CN.properties` 1:1 对齐）；持久化层实体实现 `LocalizedErrorCarrier` 接口，11 表的 `error_key`/`error_args` 列由 `BizExceptionUtils.toLocalizedError` 自动填充，console 读路径过 `LocalizedErrorRenderer` 按 Locale 重渲染。配套：worker step plugin 73 处 failure 迁三元组（`c74a9644`），V78 八表的 errorKey/errorArgs 列在 step 失败路径上真正生效；business 路径 56 文件横扫迁 i18n key（`23137b2c`）。详见 `docs/design/i18n.md` §5.1 落地阶段历史 + §6 已知 gap。
- **docs/agent-baseline.md 加 Workflow 节点参数 DSL 规范**（ADR-009）：`workflow_node.node_params` JSONB value 支持受限 JSONPath 引用上游节点产出，由 `WorkflowParamResolver` 在派发前解析。语法白名单仅 `$.nodes.<nodeCode>.output.<key>`（嵌套 `.` 下钻）+ `$.workflowRun.<key>`，**不支持** 通配符 `*` / 过滤 `[?]` / 函数 / 表达式。Worker 暴露 output key 按业务领域固定（IMPORT: fileId/recordCount/...; EXPORT: fileId/objectName/...; PROCESS: processedCount/batchKey/...; DISPATCH: receiptCode/channelCode/...）。Fail-mode：未知 nodeCode / 路径语法非法 → `BizException(error.workflow.param_ref_invalid)` 拒绝节点启动；output 字段缺失 → null fallback。配套 schema：V72 `workflow_node_run.output JSONB` 列。详见 `docs/architecture/workflow-dependency-guide.md §10` + ADR-009。
- **docs/agent-baseline.md 配置开关规范加 `batch.trigger.async-launch.enabled`**（ADR-010，历史记录）：当时描述了同步 HTTP 与异步 Kafka 双路径及灰度步骤。该开关、同步适配器和对应灰度流程后续均已移除；历史流程见 `docs/runbook/trigger-async-launch-rollout.md`。当前运行状态见 ADR-010 实施后记和 Trigger 运维手册。

### 2026-04-28
- **模块边界新增 `batch-worker-process`**(docs/agent-baseline.md "## 模块边界" 同步加)。配合 P2 PROCESS 一等公民化:`JobType`/`PipelineType` 各加 `PROCESS` 枚举值,新增独立 worker 模块,与 import/export/dispatch 完全对称。
- **`job_type` 字典加 `PROCESS`**(docs/agent-baseline.md "核心字典" 同步)。完整列表:`GENERAL / IMPORT / EXPORT / PROCESS / DISPATCH / WORKFLOW`。`PipelineType` 同步加 `PROCESS`。`BatchTopics.TASK_DISPATCH_PROCESS` 路由到 `batch.task.dispatch.process` topic。
- **PROCESS pipeline stage_code 字典扩展**(`pipeline_step_definition.stage_code` CHECK 约束):新增 `COMPUTE / COMMIT` 两个值,V74 migration 把 `pipeline_step_definition.stage_code` CHECK 重建为 superset。`ConfigPackageExcelValidator` 同步识别 PROCESS 5 stage:`PREPARE / COMPUTE / VALIDATE / COMMIT / FEEDBACK`。

### 2026-04-26
- **PMD 基线 0 violation 达成 + CI 真正阻断**（maturity-assessment §6 P1 #2 收尾）。本次集中收尾后 `mvn pmd:check -fae` 全模块 BUILD SUCCESS：DispatchChannelHealthRepository 提 7 个 mapper param key 常量；ConsoleMenuRegistry 提 ROLE_VIEWER/OPERATOR/ADMIN 常量替换 53 处；ConsoleDashboardQueryService 提 UNKNOWN 常量替换 13 处；ConfigPackageExcelValidator.validateStepRows 抽出 validateImplCode 子方法（NcssCount 解除）；AbstractSingleSheetExcelService.logImportAudit 8 参数改 ImportAuditContext record；ExcelPreviewResponse secondary constructor 加 @SuppressWarnings 豁免（docs/agent-baseline.md record 豁免规则）；9 处 FQN 改短名。Ruleset 调整：`AvoidDuplicateLiterals.maxDuplicateLiterals` 4 → 7（4-6 次局部重复属可接受），加 `exceptionList=true,false,null,UTF-8,utf-8`（语义弱字面量提常量丑）。`scripts/ci/run-full-regression.sh` 删 `\|\| true`，PMD 失败真正阻断 CI（同 jacoco 同模式）；提供 `BATCH_CI_SKIP_PMD_GATE=1` escape hatch。
- **jacoco 覆盖率门控启用**（maturity-assessment §6 P1 第 3 步）。`pom.xml` jacoco 阈值从 60%（不可达）降到 25%（起步基线，实测各模块 30-44%）；`scripts/ci/run-full-regression.sh` 删 `|| true` 让 `jacoco:check@check` 真正阻断 CI（之前覆盖率不达标完全静默）。调用语法注意：必须用 `jacoco:check@check` 而非裸 `jacoco:check`（后者走 default-cli execution 拿不到 pom 配的 rules）。提供 `BATCH_CI_SKIP_COVERAGE_GATE=1` env escape hatch（dev 本地 debug 用，CI 不应设）。提升节奏：6 个月内到 40% / 1 年内到 60%。
- **默认调度引擎切换：Quartz → HashedWheelTimer**（历史记录，方案已撤销）。当时的 wheel 默认值、回退路径和灰度计划均已被后续决策取代；Wheel 运行路径已移除，当前统一使用 Quartz。详见 ADR-033 的 Superseded 状态。
- **架构硬约束扩展（2 条）**：
  - **读写分离仅 console-api 启用**；主链路（trigger / orchestrator / worker）严禁引入。原因：状态机依赖 read-after-write 强一致性，PG 异步流复制秒级延迟会引入 race condition；且这些模块写为主，读路径分离也无收益。详见 `docs/runbook/read-replica.md` §六。
  - **模块不得覆盖 batch-common AutoConfiguration 的基础设施 bean**（`taskScheduler` / `lockProvider` 等）。要定制行为就提供扩展点 bean 让 AutoConfiguration 通过 `ObjectProvider` 注入（例：`SchedulerErrorHandlerConfiguration` 只暴露 `ErrorHandler` bean，不重新定义 `taskScheduler`）。重复 `@Bean` 同名定义会触发 `BeanDefinitionOverrideException` 启动失败（实际事故：commit 34bd6cbf 引入此 bug，5a564d9f 修复）。
- **架构硬约束扩展：Console-api 不能直接 UPDATE/DELETE outbox_event**。在模块边界审计中发现 console-api 的 `DefaultConsoleOutboxOpsApplicationService` 直接通过 MyBatis 写 outbox_event（cleanup 删 PUBLISHED/GIVE_UP，republish reset FAILED/GIVE_UP → NEW），等价于绕过 orchestrator 触发任务重新分发。`outbox_event` 是分发主链核心环节，应纳入「Orchestrator 是唯一状态主机」的保护范围。修复：orchestrator 加 `OutboxOpsApplicationService` + `OutboxOpsController`（`/internal/outbox/cleanup` + `/internal/outbox/republish`），console 通过 `ConsoleOrchestratorProxyService` HTTP 转发；console 端 `OutboxEventMapper` 删除 3 个写方法，仅保留 SELECT。
- **持久化路径说明（历史勘误）**：曾记述 console-api「豁免」自 orchestrator 的「MyBatis（运行态）/ Spring Data JDBC（配置态）」分层。**现已全平台仅 MyBatis**（见 2026-05-02 条）；console-api 与 orchestrator 同为 Mapper 落位，console-api 仍因读 runtime、写配置与复杂检索而大量使用 Mapper（`secret_version` / `workflow_node` / `tenant_quota_policy` / `file_channel_config` / `pipeline_step_definition` / `alert_routing_config` / `calendar_holiday` / `config_change_log` 等），与「双 ORM」无关。

### 2026-04-25
- **`ensurePipelineDefinition` 跨 worker 错位污染 pipeline_step_definition**：worker 启动一次任务时调 `runtimeRepository.ensurePipelineDefinition(tenantId, jobCode, pipelineType, defaultSteps)`，发现已有 pipeline 时仍**会追加** default steps（`ensurePipelineStepDefinitions` 用 step_code Set 判存在但**不检查 pipeline_type 是否一致**）。结果：当 sourcePayload 跨节点继承泄露字段（昨日修过），EXPORT worker 拿到带 `targetJobCode=TC_IMPORT_RISK_SCORE` 的 task → resolveJobCode 用错 jobCode → ensurePipelineDefinition 把 EXPORT_* 默认 steps 写入 IMPORT pipeline；DISPATCH worker 同理把 DISPATCH_PREPARE 写进 EXPORT pipeline。多次跨 worker 错位调用后，TC_EXPORT_RISK_ALERT 的 pipeline_step 长成 IMPORT_*+EXPORT_*+DISPATCH_* 大杂烩，跑起来报"找不到步骤实现: DISPATCH_PREPARE"。
  - **代码层**：`ensurePipelineDefinition` 仅在首次创建 pipeline_definition 时才调 `ensurePipelineStepDefinitions`；已存在则只读不写，避免跨 worker 错位再污染。
  - **数据层**：一次性 SQL 删 `pipeline_step_definition` 中所有 step_code 与 pipeline_type 不匹配的行（EXPORT pipeline 删 IMPORT_/DISPATCH_，IMPORT pipeline 删 EXPORT_/DISPATCH_，DISPATCH pipeline 删 IMPORT_/EXPORT_）。
  - **`batch_business` 库 vs `batch_platform.biz` schema 易混**：worker-export 的 `exportBusinessDataSource` 在 `application-local.yml` 配 `jdbc:postgresql://...:15432/batch_business`，而 `scripts/db/business/create_biz_tables.sql` 默认在当前数据库执行；运维灌种子时若不显式 `psql -d batch_business`，会落到 `batch_platform.biz` 不被 export worker 看到。本日发现的 recordCount=0 即此故障。
  - **TC_EXPORT_RISK_ALERT 端到端验证通过**：5 条 tc 风险告警从 biz.risk_alert 查出 → 1073 字节 GZIP JSON → file_record GENERATED。

### 2026-04-24
- **JOB 节点 workflow node_params 合并 + 跨节点字段泄露**（在 tc workflow 全链验证过程中挖出的两条连锁 bug）：`DefaultWorkflowNodeDispatchService.dispatchJobNode` 的 `buildChildLaunchRequest` 对 JOB 节点走独立子作业路径，和 TASK 节点的 `buildTaskPayload` 是两条完全分开的 payload 构造。历史上只有后者调 `mergeNodeParams`，所以 TASK 节点用 workflow_node.node_params 工作，JOB 节点形同虚设。同时前一个节点 buildTaskPayload 写进 sourcePayload 的 workflow 内部字段（`workflowNodeCode / workflowNodeType / targetJobCode`）会随 sourcePayload 继承到下一个节点的子作业 launch params，导致 EXPORT 节点的子 job 看到 IMPORT 节点的 `targetJobCode` → `AbstractPipelineStepExecutionAdapter.resolveJobCode` 优先用它 → 加载错 pipeline → worker 报 `unsupported export stage code: RECEIVE`。两处一并修：
  - **合并 node_params**：`buildChildLaunchRequest` 调 `mergeNodeParams(childParams, ctx.workflowNode())`。`ChildLaunchContext` 加 `WorkflowNodeEntity workflowNode` 字段，dispatchJobNode 透传。
  - **过滤 workflow 内部字段**：定义 `WORKFLOW_INTERNAL_PAYLOAD_KEYS = {workflowNodeCode, workflowNodeType, targetJobCode, _parentNodeCode, _parentVirtualTaskId, _parentWorkflowRunId, parentInstanceId}`，sourcePayload 继承进 childParams 时跳过这些 key，由当前节点重新提供。
- **Quartz cron 表达式误用修复**（重启后 reconciler 会自动同步 Quartz）：日志分析发现 `TA_IMPORT_CUSTOMER` 每小时 02 分触发、`TB_IMPORT_TRANSACTION` 每小时 01 分触发，产生 48 次/天的噪声 + 一批 `customerNo is required` ERROR。根因：DB 里 5 条 job_definition 的 `schedule_expr` 写成了 Linux 5 字段 cron（`分 时 日 月 星期`），Quartz 按 6 字段 `秒 分 时 日 月 星期` 解析 → `"0 1 * * *"`（原意每日 01:00）变成"每小时 01 分 00 秒"。3 处收敛：
  - **`TriggerSchedulerFacade.scheduleCronDescriptor` 加字段数硬校验**：`CronExpression.isValidExpression()` 之后断言字段数 ∈ {6, 7}，否则拒绝注册并在异常信息里明确提示"add a leading '0 ' for seconds"。防止未来任何 Linux cron 误用再次悄悄污染 Quartz。
  - **`TriggerReconciler` 扩展 schedule drift detection**（DB 有+Quartz 有 → 一致性检查）：原先文档明确"不做 schedule 变更检测"，用户改 DB 必须走 `toggleEnabled` 反复切或调 ops 接口。新增 `hasScheduleDrift(JobKey, TriggerDescriptor)`：CRON 比对 cronExpression + timezone，FIXED_RATE 比对 repeatInterval。不一致直接触发 `registerByJobCode` 走 `scheduleWithReplace` 的 delete-and-add 替换。保守策略：descriptor.scheduleType 为 null 或 Quartz triggers 为 empty 时不判 drift（避免 mock/异常数据误判）。守护测试 `scheduleDrift_triggersReRegister` 覆盖 CRON drift 路径。
  - **DB 数据修正**：5 条 `schedule_expr` 从 Linux 5 字段改为 Quartz 6 字段 —— `TA_IMPORT_CUSTOMER`/`TA_WF_SETTLEMENT`/`TB_EXPORT_STATEMENT`/`TB_IMPORT_TRANSACTION`/`TB_WF_RECONCILE`。重启 trigger 进程后 `TriggerReconciler` 会通过 drift 检测自动把 Quartz JobStore 里残留的旧表达式覆盖成新值。
- **ImportDataQualityService 去 customer 硬编码默认规则**：`defaultRuleSet()` 硬塞了 customer 专属的 `customerNo/customerName required` + `customerType/status 枚举` + `uniqueFields=[customerNo]`，非 customer schema（如 `IMP-TRANSACTION-CSV` 的 `txnNo/accountNo/txnType`）只要没显式配 `validation_rule_set` 就会回退到这套规则，集体报 `customerNo is required` 进死信。改为 `mergedRuleSet` 从 `field_mappings` 自动派生必填规则：遍历每条 mapping，若 `required=true` 就生成 `{fieldName: {required: true, errorCode: IMPORT_VALIDATE_REQUIRED}}` 加入 fieldRules；再叠加 `template_config.validation_rule_set` 的显式规则（覆盖派生）。各 template 按自身 schema 各司其职：IMP-CUSTOMER-CSV 继续校验 customerNo/customerName，IMP-TRANSACTION-CSV 改为校验 txnNo/accountNo。顺手删掉已无引用的 `usesGenericJdbcMapped()` 私有方法 + 空 import。复杂规则（枚举、长度、unique）仍需在 `validation_rule_set` 里显式声明，不再自动来源。
- **shutdown 期 Redis 调用收敛**（重启日志复查发现）：orchestrator graceful shutdown 时 Lettuce 先关，OutboxPollScheduler 继续 tick 抢 ShedLock → `setIfAbsent` 抛 `java.lang.IllegalStateException: LettuceConnectionFactory has been STOPPED` → 冒泡到 OutboxPollScheduler `catch (Throwable t)` 打 `ERROR Outbox 轮询异常（非数据库类）`。两处补丁：
  - `RedisShedLockProvider.lock/unlock` 的 catch 追加 `IllegalStateException`（与 `DataAccessException` 并列），统一 `rootReason()` 抽取消息格式，关闭期 return Optional.empty 视为未拿到锁。
  - `OutboxPollScheduler.pollAndReschedule` 在 `executeWithLock` 之前加前置 `gracefulShutdown.isDraining()` 短路（原先的 check 在 `executeAdvance` 里，发生在拿锁之后）；这样 shutdown 期间根本不会调用 Redis，也不会产生 WARN。
- **运行日志长期噪声 + 真错误批量处理**（跟进 2026-04-22 "收敛运行日志长期噪声" 批次；这轮抓的是日志里剩下的 ERROR/WARN 噪声大头）：
  - **`LaunchBatchDayService.upsertBatchDayInstance` 加 `DuplicateKeyException` 重试**：03:00 等整点时多个触发同时落 `default-tenant/default_calendar/<bizDate>` 的 batch_day_instance，两个线程 `findFirstByTenantIdAndCalendarCodeAndBizDate` 都返回 null，都走 INSERT 分支，第二个撞 `uk_batch_day_instance` → 500 → trigger 当 SYSTEM_ERROR 重试。外层 retry 循环现在同时抓 `OptimisticLockingFailureException`（update 分支 CAS 失败）和 `DuplicateKeyException`（INSERT 分支并发撞键），`last` 容器类型升到 `DataAccessException` 兼容两者；重试后 SELECT 已能看到对方的记录，走 update 分支收敛。
  - **`DefaultTriggerService.handleHttpClientError` 区分 422/409/404**：
    - 422 Unprocessable = 业务拒绝（典型：`current execution time is outside batch window`、tenant closed、validation 失败）→ REJECTED + WARN + 不抛异常，避免 Quartz 打 `Job threw an unhandled Exception` ERROR 并进 misfire retry；下次 cron fire 仍是同样结果，重试无意义。
    - 409 Conflict = 瞬时并发冲突（乐观锁 / 唯一键 / 幂等撞键）→ FORWARD_FAILED（trigger-retry-scheduler 自动下次 tick 再试），不抛。
    - 404 / 其他 4xx 行为不变。
  - **`AbstractApiExceptionHandler` 新增 2 个 handler**：`OptimisticLockingFailureException` / `DuplicateKeyException` 统一映射为 409 CONFLICT + WARN（而不是落到通用 `Exception` handler 打 ERROR + 500）。所有模块（trigger/orchestrator/console）的 ApiExceptionHandler 一次受益，因为它们都继承这个基类。
  - **`RedisShedLockProvider.lock` 捕获 `DataAccessException`**：Redis 瞬时故障（`QueryTimeoutException` / 连接拒绝 / 节点切主）时 `return Optional.empty()`（视为没拿到锁），下 tick 自然重试，不再冒泡到 Spring scheduler 打 ERROR。`unlock` 同理捕获并抑制（key TTL 自动释放）。
  - **`DefaultStateMachine` 自回边 NOOP 降 DEBUG**：`case "START", "CLAIM", ..., "RUNNING" -> "RUNNING"` 把 RUNNING 加进合法事件；TERMINATE/CANCEL 补 TERMINATED/CANCELLED；WAITING/CREATED/PENDING/NOOP 合并为 noop；default 分支判断 `event.equalsIgnoreCase(fromState)` → 幂等重复事件 DEBUG，其他真未知事件（如 `SUCESS` 拼错）保留 WARN。
  - **`RemoteFilesystemDispatchSupport` NAS symlink WARN 首次抑制**：加 `ConcurrentHashMap<String, Boolean> NAS_SYMLINK_WARNED`，同一 configured path 只报一次；macOS 本地 `/tmp → /private/tmp` 这种恒定 symlink 不再每次 dispatch 都刷一条。
- **异常数据排查：孤儿 job_definition 通用清理**：最初发现 `default-tenant/gen_data_cleanup` 的 `worker_group=GENERAL` 在系统里没有任何 `ONLINE/DRAINING` worker 匹配（只有 IMPORT/EXPORT/DISPATCH 三组），导致 `WaitingPartitionDispatchScheduler` 每 10s 选一次 → `DefaultWorkerSelector` WARN `no_online_workers_in_group`（累计 1073 条）。进一步调研发现同类孤儿还有 `gen_archive_purge` / `gen_index_rebuild`，以及 6 条长期 CREATED 卡住的 job_instance（launch 中断残留）。
  - `scripts/db/cleanup-orphan-general-job.sql` 重写为**通用脚本**（不再硬编码 `gen_data_cleanup`）：PART A 只读诊断（4 个 SELECT 列出将被改的范围），PART B 写事务（4 条 UPDATE 级联 CANCEL partition → instance → disable definition → 附带清 stale CREATED），PART C 事后验证。判定逻辑：`enabled=true AND worker_group <> '' AND worker_group NOT IN (online worker_groups)`；**WORKFLOW 类型的 `worker_group=''` 合法**（workflow 本身不挂 worker，节点才分），脚本已排除。
  - 脚本幂等：`UPDATE ... WHERE status IN (active states)` 只改当前活跃行，重复跑无副作用。
  - 执行记录（2026-04-24 14:01）：B-1 CANCEL 2 partition / B-2 CANCEL 3 instance / B-3 禁用 3 definition / B-4 CANCEL 5 stale CREATED；事后 orchestrator `waiting dispatch tick` INFO 立即静默（下沉到 `log.debug("no WAITING partitions this tick")` 分支）。
  - 脚本不入 Flyway，属运维一次性动作；将来新发现的孤儿组合直接再跑同脚本即可。

### 2026-04-23
- **新增 `GET /api/console/queries/partitions`**：按作业实例分页查询 `job_partition` 列表。前端 `PartitionView.vue` 此前打的 `instanceApi.partitions(instanceId)` 后端没有对应路由，只能本地裁切；补上后走服务端分页，避免大实例（分区数 > 1000）拉全量。
  - 新建 `JobPartitionQueryRequest`（extends `PageQueryRequest`，字段 `tenantId / jobInstanceId / partitionStatus`）+ `ConsoleJobPartitionResponse`（13 字段，含 `partitionNo / partitionKey / partitionStatus / workerGroup / workerCode / retryCount / businessKey / leaseExpireAt / startedAt / finishedAt`）。
  - 新建 console 侧只读 `JobPartitionMapper` + XML（MyBatis）独立于 orchestrator 的同名可写 mapper；`selectByQuery` 走 `<include refid="filters"/>` 消除 count/list 的 where 重复。
  - `ConsoleJobQueryMappers` / `ConsoleJobQueryService` / `ConsoleQueryApplicationService` / `DefaultConsoleQueryApplicationService` / `ConsoleQueryController` 接线。
  - OpenAPI 加 `/api/console/queries/partitions` path + `ConsoleJobPartitionResponse` schema + `CommonResponseJobPartitionList` wrapper；`console-api-protocol.md` 补 Changelog、endpoint 清单、过滤参数表。
  - 备注：「partition 粒度」与既有「step 粒度」（`/job-step-instances`）并存，前者 = `job_partition`，后者 = `job_step_instance`。

### 2026-04-22
- **清理 `test-data/sim/deprecated-single-sheet-imports/`**：10 份单 sheet Excel 样本（`01..10-*-full-coverage-test.xlsx`，绑定孤立租户 `test-full-coverage`）已全量删除。3 个对应控制器已 `@Deprecated`（FileTemplate / ResourceQueue / AlertRouting），其余 7 个虽未标注但流程上被整合式 Excel 和 tenant-init JSON 取代，样本无人装载。同步修 README：明确 `file_template_config` 不进整合式 Excel 是系统设计（建租户时从 `default` 克隆 + 页面单条维护），不是"gap"；批量初始化走 `tenant-init` 的 `FileTemplateConfigUpsertParam`。
- **前端整合式 Excel 按租户分工补齐枚举覆盖**（在 default-tenant 之外）：
  - **ta（零售）**：新 `TA_IMPORT_ORDER` IMPORT 6-stage 流水线（`RECEIVE→PREPROCESS→PARSE→VALIDATE→LOAD→FEEDBACK` 全链）+ 既有 `TA_EXPORT_REPORT` 补 5-stage EXPORT 流水线（`PREPARE→GENERATE→STORE→REGISTER→COMPLETE`）+ `ta_local_archive` LOCAL channel。
  - **tb（金融）**：新 `TB_DISPATCH_SETTLE` DISPATCH 6-stage 流水线（`PREPARE→DISPATCH→ACK→RETRY→COMPENSATE→COMPLETE` 全链）+ `tb_api_ingest` API channel（区别于已有 API_PUSH）。
  - **tc（风控）**：两个新 GATEWAY workflow —— `TC_WF_GATEWAY_ALL`（`joinMode=ALL`，3 branch）和 `TC_WF_GATEWAY_N_OF`（`joinMode=N_OF, joinThreshold=2`，带 FAILURE / CONDITION 边的 fallback 子路径）覆盖 `WorkflowJoinMode` 全部三值 + `workflow_edge.edge_type` 全部四值。
  - 追加脚本 `scripts/local/append-tenant-coverage.py` 幂等处理（按主键查重跳过），重复跑不会产生重复行；源于 v4 审计发现"ta/tb/tc excel 场景长尾缺口"（FEEDBACK / STORE / REGISTER / DISPATCH 全链 / API / LOCAL / ALL / N_OF / FAILURE / CONDITION）。
- **前端整合式 Excel 补齐 default-tenant 样本**：v4 硬化批次在 `multi-tenant-seed.sql` 给 `default-tenant` 新增了 4 条本地化 dispatch channel_config + 3 条探针 workflow（`wf_probe_pipeline` / `wf_probe_gateway` / `wf_probe_mixed`）+ 对应 job_definition，但 `test-full-coverage-import-suite/` 只有 ta/tb/tc 的 `*-tenant-config-package-test.xlsx`，前端 `/api/console/config/tenant-package/excel/*` 入口无法一键重放这批 seed。
  - 新增 `test-data/tenant-config-packages/default-tenant-config-package-test.xlsx`（用生成脚本 `scripts/local/gen-default-tenant-excel.py` 产出，整合式 8 sheet 结构，按需修改脚本重生）。
  - 更新同目录 `README.md`：声明四个租户样本的用途、生成脚本指针、以及已知 gap——整合式 Excel 暂不含 `file_template_config` sheet，因此 tb/tc 本轮新增的 `IMP-TXN-FIXED` / `IMP-TXN-XML` / `IMP-TRANSACTION-CSV.jdbcMappedImport` / `IMP-RISK-SCORE-JSON.jdbcMappedImport` / `EXP-RISK-ALERT-JSON.sqlTemplateExport` 目前仅落地 seed SQL，等后续整合式 Excel 增加该 sheet 后再同步。
- **`capability_tags` 数据质量审计调度器**（审计发现的唯一"异常数据妥协"回退）：`DefaultWorkerSelector.capabilityTagsContain` 为防畸形 JSON 拖垮 selector，catch 后返回 false（WARN 一条即过）——数据源头可能长期无人发现。新增 `WorkerCapabilityTagsAuditScheduler` 默认每 5 min（`batch.worker.audit.capability-tags-scan-interval-millis`）扫描 ONLINE/DRAINING worker：
  - DB 侧 `WorkerRegistryMapper.selectInvalidCapabilityTags` 用 `jsonb_typeof(capability_tags) <> 'array'` + 含非字符串元素过滤，O(activeWorkers) 扫表。
  - App 侧用 `JsonNode` 而非 `String[].class` 做二次严格校验——Jackson 默认会把 `[1,2]` 这种数值元素静默强转成字符串（这恰恰是要审计的异常数据），必须按元素 `isTextual()` 判定才能暴露。
  - 命中时 WARN 日志（采样前 10 条，`capability-tags-log-sample-limit` 可覆盖）+ `batch.worker.capability_tags.invalid.count` gauge，Grafana 可设"> 0 持续 2 周期"告警。
  - ShedLock(`worker_capability_tags_audit`, PT2M)；`OrchestratorGracefulShutdown.isDraining()` 时跳过。
  - 新增 `InvalidCapabilityTagsRecord` DTO（tenant/code/raw）+ `WorkerCapabilityTagsAuditSchedulerTest` 7 case（draining/empty/对象/标量/含数值数组/合法数组/mixed/null-blank）。
  - 顺手修 `DefaultWorkflowNodeDispatchServiceIdempotencyTest` 对 `DefaultWorkflowNodeDispatchService` 构造器的过期调用（缺 `NamedParameterJdbcTemplate` 入参，早先补 upstream partition output 查询时遗漏）。
- **v4 P0/P1/P3 批量闭环**（仅 P2 验证型场景保留）：
  - **P3-1 calendar WARN**：`DefaultTriggerService.resolveCalendar` 加 `CodeNormalizer.toConfigFormOrNull` 归一 `strict-calendar` → `strict_calendar`，消除每 30min 刷的「calendar definition not found」WARN。
  - **P3-3 P3-4 数据清理**：新增 `scripts/db/cleanup-historical-failures.sql` 按保留窗口级联清理 `job_instance`/`job_partition`/`job_step_instance`/`job_task`/`pipeline_instance`/`pipeline_step_run`/`file_dispatch_record`/`workflow_run`/`workflow_node_run`/`dead_letter_task`/`trigger_request`/`outbox_event` 一条龙。本轮跑完：146 FAILED + 4 CANCELLED 清零；146 DL 剩 3 条活跃。
  - **P1-4 EXPORT SQL 占位符白名单**：`SqlTemplateExportSecurityProperties.allowedExtraParams` 默认加入 `bizDate`，不再因「常见业务日期过滤」被拒。
  - **P1-5 DISPATCH 硬错不可重试**：`DefaultRetryGovernanceService` 加 `NON_RETRYABLE_ERROR_CODES` 集合（`DISPATCH_PREPARE_FILE_MISSING` / `DISPATCH_PREPARE_FILE_NOT_FOUND` / `DISPATCH_PREPARE_CHANNEL_NOT_FOUND` / `DISPATCH_PREPARE_INVALID` / `DISPATCH_PREPARE_PARSE_FAILED` / `EXPORT_GENERATE_NO_PAYLOAD` / `STEP_NOT_FOUND`），这类一次性硬错直接进死信，不再 EXPONENTIAL 重试 3 次浪费指数 backoff 与 DL 空间。
  - **P1-3 EXPORT 包装层校验 `id` 列**：`SqlTemplateExportSpec.parse` 在加载模板时用词界正则预检 `cursorColumn`（默认 `id`）是否在 SQL 出现，不在就直接抛 `IllegalArgumentException` 明示「either add to SELECT, or set sqlTemplateExport.cursorColumn」，避免运行期 PostgreSQL `bad SQL grammar` 难调试。
  - **P0-3 空壳 workflow 清理**：删掉 24 条 0-node 的 `workflow_definition`（跨 4 租户 × 6 workflow_code：`wf_archive_flow / wf_compliance_check / wf_data_migration / wf_full_pipeline / wf_onboarding / wf_settle_dispatch`），同时把 default-tenant 3 条指向这些空壳的 `job_definition` 禁用。
  - **P1-1 Workflow 节点 payload 串联**：`DefaultWorkflowNodeDispatchService.buildTaskPayload` 新增两层合并：
    - `mergeNodeParams`：把当前 `workflow_node.node_params`（用户在设计器配的 `templateCode` / `channelCode` 等静态字段）合并进下游 task payload。
    - `mergeUpstreamPartitionOutputs`：扫描同一 job_instance 下已 SUCCESS 的兄弟分区 `output_summary`，按保守白名单（`fileId / fileCode / batchNo / recordCount / bizDate`）抽取后写入 payload；SETTLE 生成的文件自动流向 DISPATCH 节点。
    验证：触发 `wf_eod_process` 后观察 SETTLE 分区的 `task_payload`，5 个 node_params 字段（`step / batchNo / bizType / fileCode / templateCode`）正确注入，与 `sourcePayload` 字段共存。
    跟进：经查 `WaitingPartitionDispatchScheduler` 本身没 bug。早先误判「不 release」的根因是 worker 进程在长时间运行中异常退出、心跳超时被 `WorkerHeartbeatTimeoutScheduler` 打 OFFLINE，selector 自然 `candidates=0 / no_online_workers_in_group` 静默重试。重启 workers 后 WAITING partition 立即释放。顺手给该 scheduler 加了 `waiting dispatch tick` 和 `skip partitionId=... reason=...` 两级 INFO 日志，今后此类长期停滞一目了然。
- **Workflow→worker step executor 协议错位修复**（上段副发现的根因落地）：`STEP_NOT_FOUND: DISPATCH_PREPARE` 不是 worker 把 payload.steps 当执行链解读的问题，而是 worker 拿 `request.jobCode()`（= workflow 自己的 `wf_eod_process`）去查 `pipeline_definition` → 命中的是跨 worker 的复合 pipeline（混着 EXPORT_* 和 DISPATCH_* 两类 impl_code）→ EXPORT worker 在 DISPATCH_PREPARE 上自然报错。三处修法一起上：
  - `AbstractPipelineStepExecutionAdapter.resolveJobCode` 优先读 task payload JSON 的 `targetJobCode`（orchestrator 派发 workflow TASK 节点时已经写入），确保 worker 加载本域独立 pipeline（`exp_settlement_daily` / `disp_sftp_bank` 这种纯 EXPORT / DISPATCH 的 pipeline，而不是 `wf_eod_process` 的复合 pipeline）。
  - `DefaultWorkflowNodeDispatchService.mergeUpstreamPartitionOutputs` 加两级回退查 fileId：先按 `jobInstance.traceId` 查 `file_record.trace_id`（本轮产出的文件），没有时再按 `batchNo → file_record.source_ref` 查（按业务键幂等复用的文件，如 `settlement-2026-04-22`）；抽到后注入下游 payload。DISPATCH 节点从此能看到 SETTLE 上游生成的 fileId。
  - `WaitingPartitionDispatchScheduler.buildRequest` 优先读 `partition.input_snapshot` 里 sub-job 专用的 `queueCode / windowCode`，否则才回退到 `jobInstance` 的 workflow 级值。避免 DISPATCH partition 按 `workflow_queue.resource_tag=workflow` 去找 DISPATCH worker → capability_tags=[delivery] 永远不匹配的无限循环。
  - 端到端验证：wf_eod_process（instance 219）的 SETTLE SUCCESS → DISPATCH partition 的 `task_payload` 含 `fileId=470 / channelCode=sftp_bank / targetJobCode=disp_sftp_bank` → DISPATCH worker 加载正确 pipeline 跑到 DISPATCH_SEND 阶段。最后的 `sftp_host missing` 是 channel config 种子数据硬伤，与代码无关。
- **P2 场景真实数据验证**（除压测）：逐条走通 —— drain enable/disable（orchestrator+trigger 双边，trigger 同步切 Quartz STANDBY/STARTED）、worker drain 生命周期（ONLINE→DRAINING→DECOMMISSIONED）、file archive/redispatch（file 470 `GENERATED→ARCHIVED`）、compensation 独立（`cmp-...afe1e065` JOB type SUCCESS）、LOCAL dispatch 真文件落盘、OSS dispatch 真上传、日历 holiday 插入验证。未覆盖：FIXED_WIDTH/XML（无种子模板）、GATEWAY 节点 + PIPELINE/MIXED 类型 workflow + join 模式（ALL/ANY/ANY_N）（无种子实例）、API/API_PUSH/EMAIL/NAS/SFTP 最后一公里（endpoint 占位或 channel config 种子问题）。
- **P2 未通过项种子补齐**（现位于 `batch-test-support/src/main/resources/db/testdata/multi-tenant-seed.sql` 末尾）：
  - default-tenant 4 条 dispatch channel config 重写：`sftp_bank`→`localhost:12222`（docker SFTP 映射）、`email_ops`→`localhost:1025`（MailHog-ready）、`nas_archive`→`/tmp/batch/nas-probe`、`oss_backup`→`http://localhost:19000`（本地 MinIO），全部对齐 `ChannelConfigMerge` 白名单的 key（sftp_host/smtp_host/oss_bucket/nas_remote_directory 等）。验证：SFTP 真上传到 `/home/ta/inbound/settlement-2026-04-22`；NAS 真写到 `/tmp/batch/nas-probe/settlement-{bizDate}.csv`；LOCAL + OSS 之前已绿。
  - tb 两条文件格式模板：`IMP-TXN-FIXED`（FIXED_WIDTH，record_length=70，6 定宽字段；2 行真实数据落 `biz.transaction`）+ `IMP-TXN-XML`（XML，`parseHints.xmlRecordElement=txn`；2 行真实数据落 `biz.transaction`）。XML 模板必须把 `xmlRecordElement` 放在 `query_param_schema.parseHints` 下（被 `ParseSupport.parseHints` 取），顶层或 `xml_record_element` 作为后备路径；这条遇到问题经验也记在种子注释里。
  - 两条探针 workflow：`wf_probe_pipeline`（workflow_type=PIPELINE，START→TASK→END）+ `wf_probe_gateway`（DAG，含 GATEWAY fork、并行两 TASK 分支、`joinMode=ANY` 的 MERGE gateway）。验证：instance 239 真走完 START→FORK(GATEWAY→SUCCESS)→BRANCH_A + BRANCH_B 并行派发（`failed_partition_count=2` 证明两条分支都真实执行），PIPELINE 类型 workflow 派发链路同样走通。MIXED 类型未加种子（code 路径支持，样板需另给）。
- **`ParseSupport.writeParsedRecord` 去硬编码 `CustomerImportPayload`（P1-2 修完）**：`preserveLogicalRow=false` 分支把 row 强转 `CustomerImportPayload` 的代码删除，改为原样 NDJSON 输出。主链路 I/O 形态不变（LoadStep/ValidateStep 本来就按 Map 走），但后续非 customer schema 的 IMPORT 模板即便忘配 `jdbc_mapped_import` 也不会被默默吞字段。`CustomerImportPayload` 类和 LoadStep/DataQuality 的 legacy 重载保留，与硬编码问题无关、等后续统一下线 legacy 路径时再清。同场修掉 `ImportIngressScannerTest` / `GenerateStepTest` 两个旧版构造器调用。

### 2026-04-21
- **Worker `capability_tags` 心跳上报闭环（P0-2 修完）**：让 V4-BUG-2 的 selector 代码修复真正生效。
  - `WorkerConfiguration` 接口加 `default List<String> capabilityTags()`（默认空列表，向后兼容）
  - 3 个 `@ConfigurationProperties` record（`ImportWorkerConfiguration` / `ExportWorkerConfiguration` / `DispatchWorkerConfiguration`）加 `List<String> capabilityTags` 字段 + `@Override` 把 null 归一成 `List.of()`
  - `WorkerRegistration` domain 加 `List<String> capabilityTags`；`AbstractWorkerLoop.ensureStarted` 把 `cfg.capabilityTags()` 写入 registration；`HttpWorkerRegistryClient.toHeartbeatDto` 用这个值替代原 `null`
  - 3 个 worker 的 `application-local.yml` 声明具体 tag（import=`[ingest]` / export=`[report, workflow]` / dispatch=`[delivery]`）
  - 遇到问题提示：只改 `batch-worker-core` 源码后，直接 `mvn package` 下游 worker 模块会用本地 m2 缓存的旧 jar 打包。必须先 `mvn -pl batch-worker-core install -DskipTests`，否则下游 jar 里没有新的 setter 调用。
  - 恢复 `default-tenant` 2 条 queue 的 `resource_tag`（`export_queue=report` / `workflow_queue=workflow`），之前 V4-P0-1 临时清空的状态回滚为正常。
- **多租户业务链路验证批次 v4**：详见 `docs/analysis/fix-report-v4.md` / `docs/plans/hardening-backlog.md`。修了 2 条代码 bug：
  - `TriggerSecurityConfiguration.InternalSecretFilter.setAuthenticated` 用 `AnonymousAuthenticationToken` 被 Spring Security `.authenticated()` 拒绝（trustResolver 判 anonymous）→ 换 `UsernamePasswordAuthenticationToken.authenticated(...)`。原因：`/api/triggers/management/*` 全线 403 / bypass-mode 失效。
  - `DefaultWorkerSelector.matchesResourceTag` 只比对 `worker.resource_tag` 单值，忽略 `capability_tags` JSONB 数组 → 扩展为"单值等于 OR 数组命中"，同时畸形 JSON 降级为 WARN 不抛。新增 `DefaultWorkerSelectorTest` 6 case。
- **worker-import `business` 数据源 URL 加 `?stringtype=unspecified`**（`application-local.yml`）：`GenericJdbcMappedImportLoadPlugin.setObject(String)` 绑定到 NUMERIC/DATE 列时 Postgres 不隐式 cast，导致 tb TRANSACTION / tc RISK_SCORE 批 LOAD 失败。加参数后服务端按列类型自动转换。
- **DB 改动种子化（Flyway 不承接这类；详见 hardening-backlog-v4 的 V4-P0-1）**：
  - [已完成] `biz.transaction` / `biz.risk_score` / `biz.risk_alert` 三张业务表 DDL 已落 `scripts/db/business/create_biz_tables.sql`（含索引 + CHECK）
  - [已完成] `tb/IMP-TRANSACTION-CSV`、`tc/IMP-RISK-SCORE-JSON`、`tc/EXP-RISK-ALERT-JSON` 的 `jdbcMappedImport` / `sqlTemplateExport` / `default_query_sql` 已落 `batch-test-support/src/main/resources/db/testdata/multi-tenant-seed.sql`（UPDATE 块在原 INSERT 下方）
  - [待定位] `default-tenant/exp_settlement_csv_v1` 源头暂未定位（live DB created_by='system'，可能来自 Console 上传 / 租户初始化服务），留到 P1-1 批次
  - [未入种子] `default-tenant` `export_queue` / `workflow_queue` `resource_tag` 清空、2 条 `job_definition.enabled=false`（TA_DISPATCH_ORDER / gen_reconcile）不入种子 — 属运维临时动作 / 待 P0-2 根治

### 2026-04-20
- **异常数据入口治理**：新增 `CodeNormalizer` 工具（batch-common/utils），定义两类归一规则：
  - **分组码**（`worker_group` / `tenant_id`）→ UPPER + `^[A-Z][A-Z0-9_]*$` 校验
  - **配置码**（`window_code` / `calendar_code` / `queue_code`）→ LOWER + `-` 替换为 `_` + `^[a-z0-9][a-z0-9_]*$` 校验
  入口侧在 7 个写路径统一调用 `toUpperOrNull` / `toConfigFormOrNull`（宽松版，供 Excel 预览使用）：
  `DefaultConsoleJobDefinitionExcelApplicationService` / `DefaultConsoleWorkflowExcelApplicationService` /
  `DefaultConsoleTenantConfigPackageExcelApplicationService` / `DefaultConsoleJobDefinitionApplicationService` /
  `DefaultConsoleTenantConfigInitApplicationService` / `AbstractWorkerLoop.ensureStarted`（worker 注册源头）/
  `DefaultWorkerSelector.select`（读路径回退）。
  V64 migration (`V64__normalize_code_conventions.sql`) 一次性归一 5 张表（worker_registry / job_definition /
  job_instance / job_partition / resource_queue / workflow_node / batch_window / business_calendar）的历史存量。
  修的 bug：`IMPORT` vs `import`、`always_open` vs `always-open` 并存导致 ResourceScheduler worker 匹配等值
  比较失配，WAITING 分片永久卡住。
- **`job_instance` / `job_partition` quota check 去除 WAITING 分母**：`countActiveByTenant` / `countActiveAll` /
  `countActiveByFairShareGroup` / `countActiveByTenantAndQueueCode` / `job_partition.countActive*`
  6 个 SQL 把 WAITING 也算作 "active"，而 WAITING 正是被 quota 裁决的候选集——分母含分子 → 死锁
  （WAITING 超过配额就永久卡）。改为仅统计 READY/RUNNING（job_partition 多一个 RETRYING）。
  非 quota 路径（SLA 扫描、UI 活跃计数快照）保留原语义。
- **Worker 心跳超时降级**：新增 `WorkerHeartbeatTimeoutScheduler`（batch-orchestrator），
  30s 周期 + ShedLock(PT2M)；超时阈值 `batch.worker.drain.heartbeat-timeout-seconds` 默认 90s。
  把 `status IN ('ONLINE','DRAINING') AND heartbeat_at < cutoff` 的 worker 批量降为 OFFLINE；
  不动 DECOMMISSIONED。修的 bug：系统之前没有心跳超时清理，worker 进程 crash 后 DB 里 status 仍为
  ONLINE，WorkerSelector 选中它 release partition → partition 永远不会被 claim。
- **触发器控制面收敛：`job_definition.enabled` 作为权威，Quartz 异步对账**（修 "job 被 toggle=false 但 Quartz 还 fire → orchestrator 404 刷日志" 的长期 bug）：
  - 新增 `TriggerReconciler`（batch-trigger/infrastructure/scheduler）：`@Scheduled(fixedDelay=30s)` + `ShedLock PT5M` + `@EventListener(ApplicationReadyEvent)` 首轮立扫；比较 `job_definition` 权威集合与 Quartz `GroupMatcher.jobGroupEquals(JOB_GROUP)` 列表，DB-有-Quartz-无→`registerByJobCode`，DB-无-Quartz-有→`unregisterByJobCode`；`TriggerGracefulShutdown.isDraining()` 时跳过。
  - 删除 `TriggerRegistrationStartup`（`ApplicationRunner` 启动注册）+ 配套 IT `TriggerRegistrationStartupIntegrationTest`，由 reconciler 的启动期首轮覆盖同等语义。
  - `TriggerSchedulerFacade.JOB_GROUP` 可见性从 package-private 提升为 `public`（reconciler 跨包引用）。
  - **控制面职责重划**：console `ConsoleTriggerController` 的 5 条路由 `/api/console/triggers/**` → `/api/console/ops/triggers/**`（list/{jobCode}/register/unregister/pause/resume），定位为 **Ops 救急入口**（DB 与 Quartz 漂移时的强制修复），日常业务走 `toggleEnabled`；控制器 javadoc + OpenAPI tag 加警告："在此注销 enabled=true 的 job 会被下一次 reconcile 重建"。`ConsoleRateLimitFilter.TRIGGER_PATH_PREFIX` 同步更新。
  - 对账周期配置项 `batch.trigger.reconcile-interval-millis`（默认 30000）。
  - 守护：`TriggerReconcilerTest` 6 个 case 覆盖 DB-only / Quartz-only / 对齐 / 禁用 / draining / 畸形 JobKey。
- **新增 §时区策略 + 全局时区 provider**：`BatchTimezoneProperties` (`batch.timezone.default-zone`，默认 `Asia/Shanghai`) + `BatchTimezoneProvider` bean；业务路径上的 `ZoneId.systemDefault()` 统一替换为 `provider.defaultZone()` / `provider.resolveOrDefault(tz)`，9 处调用点完成迁移（`LaunchBatchDayService` / `LaunchParamResolver` / `CalendarBizDateResolver` / `DefaultLaunchAdapterService` / `DefaultResourceScheduler` / `BatchDayCutoffScheduler`×2 / `QuotaRuntimeStateService`）。`ConsoleQuerySupport` 宽松日期解析作为明确豁免保留。`batch-defaults.yml` 补 `spring.jackson.time-zone`。
- **V62 迁移：重跑语义 + 批次日并发 + 时区快照**（对齐 `docs/archive/audit/deep-issue-analysis-v3-2026-04-20.md` 的五点设计灰色地带）：
  - `job_instance` 新增 `run_attempt INT NOT NULL DEFAULT 1` + `ck_run_attempt >= 1`；唯一键由 `(tenant_id, dedup_key)` 改为 `(tenant_id, dedup_key, run_attempt)`，同一 (job, biz_date) 可持有多次 attempts。
  - `TriggerType` 新增 `RERUN`（重跑触发）；`job_instance` / `trigger_request` 的 `ck_*_trigger_type` CHECK 同步扩展；console `/meta/enums.triggerType` 由反射自动下发不用改 schema。
  - `batch_day_instance` 加 `version BIGINT NOT NULL DEFAULT 0`（Spring Data JDBC `@Version` 乐观锁）+ `timezone_snapshot VARCHAR(64) NOT NULL DEFAULT 'UTC'`（创建时从日历 timezone 抓快照，后续回放不受日历改 tz 影响）。
- **`DefaultLaunchService.launch` 承认 RERUN 语义**：triggerType=RERUN 时不走"existing-instance=duplicate"短路；新建实例时 run_attempt = MAX+1，parent_instance_id 指回上次 attempt；RERUN 并发撞 23505 直接抛，不再误判为幂等重复。
- **`BatchDaySettleScheduler` 状态机竞态收敛**：`settle()` 去掉 @Transactional，改为循环内 `selfProvider.getObject().settleOne(candidate, now)`（`REQUIRES_NEW`），单条 CAS 冲突只跳过该条，其他候选不受影响；捕获 `OptimisticLockingFailureException` 日志后下 tick 重扫。
- **`LaunchBatchDayService.routeLateArrivalIfNeeded` 原子化**：late-rejected 路径从"先改内存 → 再 UPDATE DB"改为 `updateTriggerType(..., expectedTriggerType='EVENT')` CAS；ROW=0（并发已改走）直接返回原 request，不再覆盖内存。`TriggerRequestMapper.updateTriggerType` 签名加 `expectedTriggerType` 参数，XML WHERE 带 `and trigger_type = #{expectedTriggerType}`。

### 2026-04-19
- **新增 §字符编码 + §配置开关规范**：两节详细落地清单移到 `docs/coding-conventions.md §20 / §21`，docs/agent-baseline.md 仅保留核心规则指针。
- **`testing-open` → `bypass-mode`**：`BatchSecurityProperties` 字段/方法重命名，16 处业务 + 9 处测试全部迁移；保留 `setTestingOpen` setter + `@DeprecatedConfigurationProperty` 兼容旧键一个版本。默认值矩阵：IDE local=`true` / docker-compose=`false` / prod=`false` + @PostConstruct 守护。
- **全栈 UTF-8 契约**：新建 `EncodingUtils`（10 处 `Charset.forName(...)` 迁移），`Dockerfile.app` + `batch-defaults.yml` + 根 pom 补 UTF-8 配置；`docker-compose.yml` 四个中间件统一 `BATCH_LOCALE=C.UTF-8`。导出硬编码 UTF-8，导入保留 `file_template_config.charset` 透传。
- **§领域数据字典 `schedule_type` 与枚举对齐**：删除文档中多出的 `EVENT` / `ONE_TIME`（实际枚举仅 3 值）；起因是 tc Excel 按旧文档填 `EVENT` 被 validator 判 invalid 导致整包 apply 回退。

### 2026-04-18
- **版本管理改 Maven CI-friendly `${revision}`**：根 pom 统一入口（默认 `1.0.0`，非 SNAPSHOT），11 个子模块改用 `${revision}`；根 pom 加 `flatten-maven-plugin` 保证 install/deploy 后下游能解析；`build-apps.sh`、`deploy/docker/Dockerfile.app` 由 `-Dmaven.test.skip=true` 改为 `-DskipTests`（前者会阻断 `batch-common:tests` 依赖链）；`scripts/ci/security-scan.sh` 硬编码 jar 路径改为 glob 匹配。文档示例（`docs/design/*.md` / `docs/runbook/security-scan.md` / `security-scan/README.md`）同步。
- 新增 **§版本管理** 和 **§变更记录** 两节；§Java 代码风格 提示 Lombok 枚举样式。

### 2026-04-17
- **`CodedEnum` 接口重命名为 `DictEnum`**：与项目术语"字典"对齐；76 个文件的 `implements` / `import` / 调用处同步，跨 60 个枚举 + 10 个 Excel 应用层 + 守护测试 + 协议文档。
- **60 个枚举统一 Lombok 样式**：`@RequiredArgsConstructor` + `@Accessors(fluent = true)` + `@Getter`，删除所有手写构造器和 `code()` / `label()` accessor；每个枚举从 20+ 行样板降至 ~10 行。
- **抽取 `DictEnum.fromCode` / `codes` / `labels` 静态工具**：消除 35 个枚举各自的 `public static Set<String> codes()` 副本、5 个枚举各自的 `fromCode` 循环体；5 个有特殊语义的 `fromCode`（`CatchUpPolicyType` / `WorkflowJoinMode` / `ShardStrategy` / `RunMode` / `FileStatus`）改为薄包装。§领域数据字典 更新 Lombok 样板说明 + 通用工具说明。
- **`ConsoleMetaQueryService.buildEnums` 新增 20 个枚举 key**：`priorityLevel` / `aiPromptDecision` / `checksumType` / `workflowJoinMode` / `fileDispatchRunStatus` / `fileDispatchStatus` / `fileReceiptStatus` / `pipelineRunStatus` / `compensationStatus` / `retryScheduleStatus` / `encryptType` / `compressType` / `errorSinkType` / `priorityBand` / `stepInstanceStatus` / `runMode` / `skipAction` / `workflowNodeRunStatus` / `deadLetterReplayStatus` / `skipThresholdMode`；同步 OpenAPI `CommonResponseMetaEnums` schema。
- **新增守护测试 `ConsoleMetaEnumRegistrationTest`**：扫描 `io.github.pinpols.batch.common.enums` 包，强制每个公共枚举二选一 —— 要么在 `REGISTRATIONS` 里注册暴露给前端，要么加入 `EXCLUDED` 白名单并注明原因；同时断言所有公共枚举必须实现 `DictEnum`。
- `ConsoleMetaQueryService.EnumReg` 精简为 `(key, enumClass)` 两字段；委托 `DictEnum::code`、`DictEnum::label`。
