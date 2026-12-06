# 开发环境验收：本地业务场景与测试用户边界

本页只记录本机开发环境（`local` profile）的联调结果。它不是生产上线验收，不能作为目标环境、预发或生产发布的签收。

- 签收人：cusor
- 日期：2026-12-06
- 环境：开发环境。本机 `local` profile，Console `http://127.0.0.1:18080`，前端 Vite `http://127.0.0.1:5173`。
- 基线：后端 `c5c2e3d0b`，前端 `62e075329`。
- 范围：已有测试账号的登录、本租户业务读、跨租户拒绝和写操作拒绝。浏览器核对了租户用户、租户管理员和审计员的菜单与页面。
- 排除：未重置数据库，未运行 `sim-harness.sh`，未改账号口令，未创建租户或作业。本记录不是 G01–G09，也不是生产上线或目标环境签收。

用户确认当前 `main` 的全量门禁已经通过。对应 GitHub Actions [file-batch-system run 47608229384](https://github.com/pinpols/file-batch-system/actions/runs/47608229384) 于 2026-12-06T04:26:31Z 成功。同日会话里的 `be-acceptance.sh` 在单测、集成测试和 E2E 步骤留下失败日志，那些日志不作为本页签收依据，也不推翻上述全量门禁。

## 结论

以下结论只对这次本机开发环境成立，不外推到生产。

带 `batch_console_token` 的四类正式角色，本租户读取、跨租户拒绝和写操作拒绝与 Controller 注解一致。本地 `batch.security.bypass-mode=true` 使无 Cookie 请求变成 `testing-console-user` / `ROLE_ADMIN`，这项不能签成生产认证边界。

同日补测了作业执行、调度资源、文件批次和实例运维。小批量、第二批和 3000 行导入按租户落库，对应导出和分发成功。入站对象曾被对账登记成 `default-tenant`；复查后 `ingress/{tenant}/` 按路径租户登记，四份对象已加载进对应业务表。`40-run-day.sh` 改用小写模板码后，`ta/tb/tc` 单日 12 次里 11 次接受。

## 本地 profile 边界

无 Cookie 的 `GET /api/console/auth/me` 返回 200，身份是 `testing-console-user`，权限是 `ROLE_ADMIN`。无 Cookie 的审批通过探测返回 404「审批单不存在」，说明请求已按管理员通过鉴权，只是单据不存在。Vite 代理上的同一接口同样返回这个身份。

前端登录页仍要求输入账号。登录成功后，`/auth/me` 返回该账号自己的用户名、租户和权限。下面的矩阵都使用登录 Cookie，并带上 `X-XSRF-TOKEN`。

启动告警审计为 `RUNTIME_WARNINGS total=36 expected=13 action_required=1`。进程保持运行，本页不把这次启动签成干净启动。

## 账号

| 账号 | 库内租户 / 权限 | 本次登录 | 说明 |
|---|---|---|---|
| `admin` | `system` / `ROLE_ADMIN` | 出厂口令成功，`mustChangePassword=true` | 读本租户与 `ta`，空单据审批到达 404 |
| `auditor` | `system` / `ROLE_AUDITOR` | 出厂口令成功，`mustChangePassword=false` | 文档中的 `auditor123` 与当前库不一致。可跨租户读，不能审批、建租户、建作业 |
| `config-admin` | `system` / `ROLE_ADMIN` | 出厂口令成功，`mustChangePassword=true` | V149 已把 `ROLE_CONFIG_ADMIN` 升级为 `ROLE_ADMIN`。文档仍写 `ROLE_TENANT_ADMIN` 和 `config123` |
| `tenant-user` | `default-tenant` / `ROLE_TENANT_USER` | 文档口令 `tenant123` 返回 401；口令哈希与 V52 出厂哈希相同，出厂口令成功 | 只能读 `default-tenant` |
| `op-tx` | `tx` / `ROLE_TENANT_USER` | E2E 口令 `admin123` 成功 | `tx` 当前没有作业定义；跨租户读 `ta` 返回 403 |
| `tadmin-ta` | `ta` / `ROLE_TENANT_ADMIN` | E2E 口令 `Admin@123abc` 成功 | 可读写 `ta`，租户列表只有 `ta`，不能创建租户，不能审批 `tx` |

`local-development.md` 和 `docs/api/console-api-protocol.md` 仍写四个账号都属于 `default-tenant`，口令分别为 `admin123`、`auditor123`、`config123`、`tenant123`。这与 V52、V149 和当前库不一致。本次未改这两份手册。

## 业务读

查询使用 `pageNo=1&pageSize=5`。作业定义默认只返回启用项；`ta` 库内 13 条，其中启用 12 条、停用 1 条。`includeDisabled=true` 时 `admin` 看到 13 条。

| 场景 | admin | auditor | tenant-user | op-tx | tadmin-ta |
|---|---|---|---|---|---|
| 本租户作业定义 | `system` 0 | `system` 0 | `default-tenant` 6 | `tx` 0 | `ta` 12 |
| 读取 `ta` 作业 | 200 / 12 | 200 / 12 | 403 租户不匹配 | 403 租户不匹配 | 200 / 12 |
| 缺少 `tenantId` 的作业编码 | 400 | 400 | 400 | 400 | 400 |
| `ta` 工作流运行 | 200 / 6029 | 200 / 6029 | 403 | 403 | 200 / 6029 |
| `ta` 工作流定义 | — | — | — | — | 25 |
| 本租户文件汇总 | 0 | 0 | 今日到达 2，待处理 18 | 0 | 已处理 6019 |
| 读取 `ta` 文件汇总 | 已处理 6019 | 已处理 6019 | 403 | 403 | 已处理 6019 |
| 租户列表 | 34 | 34 | 403 | 403 | 1，只有 `ta` |
| `GET /tenants/ta` | 200 | 403 | 403 | 403 | 200 |
| 本租户审批查询 | — | `ta` 7 | — | `tx` 2 | `ta` 7 |

`tenant-user` 把 `X-Tenant-Id` 改成 `ta` 后，查询 `ta` 仍是 403。同一错误头下去查自己的 `default-tenant` 也是 403，请求按失败关闭，没有放大到其他租户。

`auditor` 能列出租户，不能打开单个租户详情。这与列表注解 `ADMIN_OR_TENANT_ADMIN_OR_AUDITOR`、详情注解 `ADMIN_OR_TENANT_ADMIN` 一致。

## 写边界

空 JSON 会在方法鉴权前返回 400。下表使用能通过字段校验、但不会命中真实单据的请求。审批单号为 `PROBE-NOT-EXIST`。建租户和建作业只对应当被拒绝的角色发送完整字段。

| 操作 | 允许角色 | 拒绝角色 |
|---|---|---|
| 审批通过 | `admin`、`tadmin-ta` 对本人租户返回 404「审批单不存在」 | `auditor`、`tenant-user`、`op-tx` 返回 403。`tadmin-ta` 对 `tx` 返回 403「租户不匹配」 |
| 创建租户 | 未对 `ROLE_ADMIN` 发送可落库字段 | `auditor`、`tenant-user`、`op-tx`、`tadmin-ta` 均 403 |
| 创建作业定义 | 未对 `ROLE_ADMIN`、`ROLE_TENANT_ADMIN` 发送可落库字段 | `auditor`、`tenant-user`、`op-tx` 均 403 |

事后 `batch.tenant` 中没有 `probe-boundary-zz`，`batch.job_definition` 中没有 `probe-boundary-job`。

## 浏览器

前端 `http://127.0.0.1:5173/login` 在 bypass 开启时仍显示登录表单。

- `tenant-user` 用文档口令提交后，页面提示「用户名或密码错误」。出厂口令进入 `/ops/summary`，侧栏身份是「租户用户」，当前租户 `default-tenant`。菜单没有审批中心和平台管理。直接打开 `/system/tenants` 和 `/approvals` 都回到 `/ops/summary`。
- 作业定义页列出 `default-tenant` 的 6 条启用作业。`新建作业`、`快速表单`、`配置包导入` 和 `手动触发` 为禁用。
- 文件列表默认业务日为 2026-11-30 至 2026-12-06，表格文案是「当前租户还没有任何文件」。汇总卡仍是今日到达 2、待处理 18。点「待处理」后状态变为「已接收」，列表出现 15 条并可以翻页。这些文件的到达时间在 2026-11-24 至 2026-12-06，业务日为空，所以默认业务日筛选把它们排除了。接口在不带业务日时返回该租户 125 条文件。
- `tadmin-ta` 进入后租户是 `ta`，菜单有审批中心和平台管理。控制面板业务日 2026-12-06 显示成功 12、失败 1、运行中 1，并有待审批、失败运行、离线 Worker、未处理告警和 Outbox 重试。作业页可「快速表单」和「编辑」；「新建作业」和「配置包导入」禁用，因为这两项只给 `ROLE_ADMIN`。租户实例页只有 `ta` / `E2E fixture ta`，没有新建租户按钮。
- `auditor` 登录后身份是「审计员」。浏览器沿用了上一位用户留在本地的当前租户 `ta`，因此控制面板能看到 `ta` 的运行。侧栏有平台管理，没有审批中心。直接打开 `/approvals` 回到 `/ops/summary`。接口仍允许审计员查询审批，不允许审批通过。

## 作业执行、资源分配、文件批次与运维

开放业务日只有 `2026-12-06`。`2026-12-02` 至 `2026-12-05` 已是 `SETTLED`，再触发返回 409「业务日已关闭」。`ta` 的专属 Worker 全部离线，`allow_shared_worker_fallback=true`，实际任务由 `default-tenant` 的在线 Worker 执行，队列仍是租户自己的队列。

| 场景 | 结果 | 资源 |
|---|---|---|
| `TA_COV_ATOMIC`、`atomic_sql_demo` | SUCCESS | `atomic-node-1`；队列 `ta_cov_queue` / `atomic_queue` |
| `TA_IMPORT_CUSTOMER` 小批量 20 行 | SUCCESS，只写入 `ta` | `import-node-1`，`ta_import_queue` |
| `TB_IMPORT_TRANSACTION` 20 行 | SUCCESS，只写入 `tb` | `import-node-1`，`tb_import_queue` |
| `TC_IMPORT_RISK_SCORE` 20 行 | SUCCESS，只写入 `tc` | `import-node-1`，`tc_import_queue` |
| `ta` 第二批 25 行 | SUCCESS，`customer_account` 中 `BATCH2` 25 行 | 同上 |
| `ta` 大批量 3000 行 | SUCCESS，`BULK` 3000 行，其他租户为 0 | 同上 |
| `ta` 导出该批 | SUCCESS，生成文件 280186 字节，租户 `ta` | `export-node-1`，`ta_export_queue` |
| `tb` / `tc` 小批量导出 | SUCCESS，1706 字节 / 1181 字节 | `export-node-1`，各自导出队列 |
| 分发文件 15631 到 `ta_local_archive` | SUCCESS | `dispatch-node-1`，`ta_dispatch_queue` |
| `TA_COV_PROCESS` | SUCCESS | `process-node-1`，`ta_cov_queue` |
| `TA_COV_DISPATCH` 不带 `fileId` | FAILED，`DISPATCH_PREPARE_FILE_MISSING` | 已分到 `dispatch-node-1` 后失败 |
| `TA_COV_BUNDLE_IMPORT` | 工作流 FAILED，`BUSINESS_ERROR` | 节点 JOB 失败 |
| `TA_COV_EXPORT` | 工作流停在 RUNNING，节点 READY，观察窗口内没有作业实例 | 未完成 |
| 大文件入站 | `ta` 18377868 字节、`tb` 21866749 字节、`tc` 6555650 字节，状态 RECEIVED | 对象在 `ingress/<租户>/`，`file_record.tenant_id` 却是 `default-tenant` |
| 小文件入站 44 字节 | RECEIVED | 同样记到 `default-tenant` |
| 大写模板码 `TA_IMPORT_CUSTOMER_TPL` | FAILED，`IMPORT_LOAD_CONFIG_INVALID` | 小写 `ta_import_customer_tpl` 才能加载 |
| 停用作业的工作流 `JOB-WF-19` | 400，工作流图校验失败，不能启动 | 未创建实例 |
| 超长 payload、非法业务日 | 400 | 未创建实例 |

`scripts/sim-4day/40-run-day.sh 2026-12-06 20 ta tb tc` 用的是大写模板码，12 次里脚本自己计为 3 次接受。上面的小批量、第二批和 3000 行是改用库内小写模板码后的结果。没有执行 `00-clean.sh`，也没有克隆 t04–t10。

## 复查：入站租户与模板码

错记租户的不是入站扫描器。当时没有 ACTIVE 归属，扫描器直接返回，没有登记这些对象。登记来自对象对账：`FileGovernanceStorageMaintenance` 把桶里没有文件记录的对象一律写成 `reconcile.default-tenant-id`。`ingress/ta|tb|tc/...` 因此进了 `default-tenant`，状态停在 `RECEIVED`。

复查改了三处，证据来自本机开发环境重启后的 Orchestrator：

- 对账遇到 `ingress/{tenantId}/` 时，只在 `batch.tenant.status=ACTIVE` 时用路径上的租户，并在该租户的 RLS 上下文里登记。未知租户和 `incoming/` 这类普通对象仍用默认租户。单测 `FileGovernanceReconcileTenantTest` 通过。
- `40-run-day.sh` 的六处模板码改为库内小写值。作业码仍是大写。
- `30-gen-bigfiles.sh` 的交易大文件把 `txn_date` 写成了 `big-N-N`。格式改为业务日加 `remark-N`。

本地 Orchestrator 已用新包重启。新对象 `ingress/tb/tb-tenant-probe-20261206.csv` 由对账登记为租户 `tb`、文件 `15642`、状态 `RECEIVED`。原先四条记录改回路径租户后，用 `storagePath` 加载，并显式传空 `content`，避免作业默认的样例正文盖住对象：

| 对象 | 租户 | 结果 |
|---|---|---|
| `ingress/ta/ta-customer-BIG-20261202.csv` | `ta` | `LOADED`，`biz.customer_account` 中 `TA-BIG-` 200000 行，其他租户 0 |
| `ingress/tc/tc-risk-BIG-20261202.csv` | `tc` | `LOADED`，`biz.risk_score` 中 `TC-BIG-` 100000 行，其他租户 0 |
| `ingress/tb/tb-transaction-BIG-20261202.csv` | `tb` | 原文件 `txn_date=big-2-2` 转换失败。补上 `2026-12-02` 后重新上传，`LOADED`，`TB-BIG-` 300000 行 |
| `ingress/ta/ta-customer-SMALL-20261206.csv` | `ta` | 原 44 字节只有两列，解析报 `delimited_header_missing`。换成模板表头的一行后 `LOADED`，`SMALL-1` 1 行 |

`ROWS=5 bash scripts/sim-4day/40-run-day.sh 2026-12-06 5 ta tb tc` 脚本自计 `11/12`。导入和导出都接受。未接受的是 `TC_WF_RISK_PIPELINE` 的 `NODE_DISPATCH`，错误是 `fileId missing`。`TA_WF_SETTLEMENT` 和 `TB_WF_RECONCILE` 没有这个分发节点，两次工作流都是 SUCCESS。

实例运维只对平台管理员开放：

- `admin` 暂停正在运行的 `TB_EXPORT_STATEMENT` 177193，状态变为 `PAUSED`，随后恢复为 `RUNNING`。
- `admin` 重跑 `TA_COV_ATOMIC` 177184 得到新实例 177194，状态 SUCCESS。
- `admin` 对已失败实例点取消或暂停，返回 409，状态机拒绝从 `FAILED`/`SUCCESS` 转出。
- `admin` 用 `tenantId=tx` 取消 `ta` 的实例，返回 404。
- `tadmin-ta`、`auditor` 调用取消、终止或重跑返回 403。`op-tx` 对 `ta` 的实例和导出文件返回 403「租户不匹配」。
- 重跑请求缺少业务日返回 400。

查询 `ta` 的 Worker 时，结果里有 `ta` 的离线专属 Worker，也有 `default-tenant` 的在线共享 Worker。`op-tx` 查询 `tx` 只能看到共享在线 Worker，看不到 `ta` 的专属 Worker。队列管理接口只允许 `ROLE_ADMIN`；租户管理员可以通过 `/api/console/meta/queues` 看到本租户 4 条队列，不能看 `ta` 以外的队列。

## 未关闭

- 本地 bypass 下的匿名管理员身份不能作为生产认证签收。
- 本地开发手册和 Console API 协议里的四个默认账号、口令和租户与 V52、V149 及当前库不一致。
- 文件列表在默认业务日筛选下使用「当前租户还没有任何文件」，同一页汇总卡已经显示待处理 18。
- 审计员控制面板提供「去审批」，页面路由又把 `/approvals` 送回控制面板。
- 启动告警审计未达到脚本预期数量。
- `TA_COV_BUNDLE_IMPORT` 失败，`TA_COV_EXPORT` 在观察窗口内没有离开 READY。
- `TC_WF_RISK_PIPELINE` 的分发节点没有 `fileId`，`40-run-day.sh` 对 `ta/tb/tc` 的复查是 11/12。
