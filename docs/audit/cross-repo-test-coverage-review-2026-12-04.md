# 前后端测试与验收覆盖评审

> 日期 2026-12-04。后端 `file-batch-system` 的 `main@a694ecc04bdd11193d00994cd88c660ff91b3708`，前端 `batch-console` 的 `main@427f4ee18ad5e7f4340a2ec0e2abd5fd8f67a4fd`，已与两仓远端核对。起始工作树干净。范围为联合发布相关的入口、用例选择、重点断言、数据来源及历史执行证据。采用索引与分片全量比对、夹具静态检查、关键风险路径抽查和 GitHub 实际运行核验。实际部署及逐用例源码语义未做穷举。

## 结论

现有自动化已覆盖常用主链、多个真实依赖及关键恢复路径，可以作为下一阶段验收底座。**数据覆盖还不足以签收全场景。** 前端收集和配置包用例的修复已提交。下一阶段使用同一发布候选记录实际执行场景、数据哈希、环境开关和业务副作用。本轮列出的缺口是已复现的测试入口问题或缺少对等证据的验收范围，业务缺陷仍以实际失败路径裁定。

## 当前证据边界

| 证据 | 核查结果 |
|---|---|
| 后端 E2E 分片 | 当前有 58 个顶层 `*E2eIT` 类。Full CI 和 Staging Gate 的选测清单均匹配，覆盖守卫实跑通过。类在分片内只证明入选，实跑以 job 和测试报告为准。[E2E 覆盖索引](../testing/e2e-coverage.md) |
| 后端 Full CI 首次运行 | `a694ecc04` 的 `E2E 15 / terminal recovery and workflow catch-up` 失败，三次尝试均在 Maven Central 429 导致 Surefire JUnit Platform 3.6.1 的 POM 未解析时退出。该分片未完成。此前 `cf19b2b9c` Full CI 成功，证据归该提交。[首次失败任务](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/job/144875025136) · [前一成功运行](https://github.com/pinpols/file-batch-system/actions/runs/47266276491) |
| 前端 CI 与浏览器入口 | `427f4ee18` 的 Full CI 成功，实际包括静态检查与 Vitest、镜像扫描等。目标环境 Playwright 由独立 Staging Gate 运行。原主干配置复现浏览器全量收集失败，修复与定向实跑见下方处理记录。[前端 Full CI](https://github.com/pinpols/batch-console/actions/runs/47283392564) · [前端 staging-gate](https://github.com/pinpols/batch-console/blob/427f4ee18/.github/workflows/staging-gate.yml#L113) |
| Workflow 联合验证 | 36 行专属矩阵为 24 项正式已验证、12 项部分验证。剩余 R05 / R12 / R21 / R23 / R24 / R25 / R26 / R27 / R29 / R32 / R34 / R36，按原矩阵核对 EX-01、EX-03、EX-04。部分验证有本地证据，关闭依赖目标拓扑、容量或部署后观察。[Workflow 矩阵](../plans/workflow-daily-integration-acceptance-matrix-2026-10-14.md) |
| 三租户夹具 | 当前静态结构检查 1 项通过，逐包核对了 ta、tb、tc。2026-11-03 的本机 harness 有基础 36 个、触发矩阵 8 个成功结果，真实 HTTP/Testcontainers 导入也有历史证据。此次复核未重跑真实导入与业务执行。[三租户验收记录](../plans/tenant-coverage-packages-2026-11-03.md#harness-固化) |
| 候选部署 | GitHub 上两仓均未返回 Deployments 记录。最近成功 Staging Gate 分别指向后端 `e0271d4c` 和前端 `cfc31cfc`，与本次主干不相同。本轮未取得同一候选在目标环境的版本、制品与业务签收证据。[后端历史记录](https://github.com/pinpols/file-batch-system/actions/runs/41968215677) · [前端历史记录](https://github.com/pinpols/batch-console/actions/runs/36147392092) |

## 优先处理的缺口

| 优先级 | 已确认问题或范围 | 下一阶段关闭证据 |
|---|---|---|
| **P0 测试入口** | 前端用仓库命令运行全量 Playwright `--list` 返回 1、收集 0 个用例。配置只排除了视觉专用 spec，默认搜索同时命中 `e2e/fixtures/runtime-progress/throttledObjectProxy.test.ts`，该文件导入 Vitest，Playwright 在 CommonJS 加载阶段报错。[Playwright 配置](https://github.com/pinpols/batch-console/blob/427f4ee18/playwright.config.cjs#L4) · [命中的 Vitest 夹具测试](https://github.com/pinpols/batch-console/blob/427f4ee18/e2e/fixtures/runtime-progress/throttledObjectProxy.test.ts#L1) | A02 让普通、全量、跨浏览器入口明确收集 Playwright 用例，Vitest 仍执行代理夹具测试。核对修复后完整分母，再执行 browser suite。 |
| **P0 候选证据** | 后端主干 Full CI 第一次运行的 E2E 15 因依赖下载未完成。两仓没有同一候选的目标环境实测记录。[失败任务](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/job/144875025136) · [G01–G02](../runbook/go-live-readiness.md#联合放行签收) | A01–A02 在固定候选上核对分片和真实部署指纹。基线分片复跑及首次失败日志见本轮处理记录。 |
| **P1 配置包浏览器回归** | 必验导入用例复用的定位器仍期待“开始上传”和“拉取预览”。当前向导实际使用“上传并预检”“刷新预检结果”。该必验用例断言 Apply 响应与完成面板。目标租户、变更行和业务运行仍要由独立回读补齐。[用例](https://github.com/pinpols/batch-console/blob/427f4ee18/e2e/excel-import.spec.ts#L29) · [当前词条](https://github.com/pinpols/batch-console/blob/427f4ee18/src/locales/zh-CN.ts#L633) | A09 用已有语义选择器和当前 i18n key 修定位，在同版后端重跑上传/预检/修正/应用，校验确认租户、文件名及实际持久化结果。 |
| **P1 跳过与数据假绿** | 常规 staging 调用 `test:e2e:all` 并传 release/seed 标志。检索发现 32 个前端 spec 文件显式引用 `E2E_*REAL` 开关当作启用条件，需逐个核对本轮实际开关与前置数据。发布报告的强制判定以 `@release-required` 为范围。6 个标签中 4 个检查页面和 API 数据一致、1 个覆盖配置导入、1 个要求有作业实例 seed。四页数据测试用整个 body 中的字符串匹配 API 某条记录，无法证明行身份或完整过滤范围。[发布报告工具](https://github.com/pinpols/batch-console/blob/427f4ee18/scripts/report-playwright-release.mjs#L66) · [四页断言](https://github.com/pinpols/batch-console/blob/427f4ee18/e2e/business-data-strict.spec.ts#L65) | A02/A07 为本轮启用能力列明专项命令、执行状态与样本数量。同名、分页及切租户用例绑定实际行 ID、请求参数与回读结果，禁止以空列表、任意文本或未启动的专项签收。 |
| **P1 触发、日切与分支组合** | ta/tb/tc 样本含三种汇聚、条件/失败边、WAIT 和作业依赖。harness 的 CATCH_UP 从已用 SQL 准备的 `CLOSED_DAY_REJECTED` occurrence 发起；记录证明后续补跑成功，Quartz 自己产生该 occurrence 仍须另取证。Workflow 另外有相关真实用例，需在冻结候选上验证各自前置条件。[harness 边界](../plans/tenant-coverage-packages-2026-11-03.md#harness-固化) · [真实 Quartz 用例](https://github.com/pinpols/batch-console/blob/427f4ee18/e2e/quartz-daily-progress-real.spec.ts) | A12–A16 覆盖真实调度→拒绝记录→审批/补跑→根/子运行→业务结果。对账 DST、迟到、多目标、依赖未满足与重复输入。 |
| **P1 Worker、路由与目标负载** | 五类 Worker 的路径、部分坏输入和恢复有分层测试。新共享池的策略及 Console 投影已有单测。实际共享池的选择必须与真实 claim、Kafka 消费、角色和租户对齐。12 月 4 日本机 benchmark 在 25 rps 受理 100,000 个请求，p95 568 ms，测量窗口内仅 22,876 个根运行完成，约 7.7 万仍在积压。200 rps 轮次出现 Trigger 重启和大量请求失败。该数据已证明受理与业务完成有两个不同上限。[共享池变更 #1531](https://github.com/pinpols/file-batch-system/pull/1531) · [Worker 恢复矩阵](../plans/worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同) · [压测报告](../verifications/load-test-10w-benchmark-2026-12-04.md) | A17–A25/A28 在目标数据上核对文件、表、租户、唯一提交及外部回执。单列受理、终态和排空时间，按业务窗口签收。 |
| **P1 存量与外部证据** | 容器集成覆盖部分迁移及真实 PostgreSQL 约束。V394 仍依赖目标库孤儿和写入切换预检，旧 schema 与归档数据组合需对账。外部收件、供应商幂等、真实 OIDC/AI、OTLP、PITR 与混版恢复依赖本轮实际配置。现有监控专项中，规则和接收器存在可由 API 验证，最后一跳送达仍需真实证据。[迁移预检](../plans/database-reference-integrity-remediation-2026-10-18.md) · [监控专项](https://github.com/pinpols/batch-console/blob/427f4ee18/e2e/monitoring-platform-real.spec.ts#L25) | A26–A31 保留迁移前后及恢复后的业务对账。用真实环境验证告警触发/解除、实际收件和外部回执，留存有权限的执行证据。 |
| **P2 交互边界** | 前端 #433、#434 已补移动端运行进度、焦点归还与完整 Trace 复制的代码或测试。桌面/模拟视口、路由可访问和真机手势、软键盘、辅助阅读及弱网是不同证据。[移动端测试 #434](https://github.com/pinpols/batch-console/pull/434) · [发布验收矩阵](https://github.com/pinpols/batch-console/blob/427f4ee18/docs/testing/release-acceptance-matrix.md) | A06 复用现有自动化，再签收 iOS Safari/Android Chrome 值班任务、跨断连和重连，按真实机型与浏览器版本记录。 |

## 数据充分性

仓库中的 7 个租户配置 XLSX 由 4 个原 seed 包和 3 个覆盖样本组成。覆盖样本每包包含 8 个可执行 Job 类型、禁用 GENERAL 占位和 3 个组合 Workflow，源校验核对 11 个数据 sheet、目标租户、节点和边、无环及引用。三个样本 SHA-256 如下。

| 包 | SHA-256 |
|---|---|
| ta | `c5f3ade467f82f6cd5d1d9261b41152bb57d936a4e6d7073cd1cda0abb5e1a3e` |
| tb | `08dfd7cf2e2e6e220ae6c132993230a75aa628544ea65f79fa3b445ddee19060` |
| tc | `c9dfb987f5b944804d3c9969e21d6544a53556c626bfa921c753cb32577b5588` |

| 数据维度 | 足够证明的范围 | 本轮仍需准备与核对 |
|---|---|---|
| 配置结构 | 正常包的表头、类型、依赖图、租户身份及不自动调度，历史独立 HTTP 导入 | 当前浏览器三包写入与回读。差异更新、陈旧预览、缺引用、旧版本、空包、大包、错租与失败回滚各用独立预期。 |
| Worker 产物 | 已有模拟/本地执行的文件、业务表和对端夹具，覆盖部分正常与恢复用例 | 原覆盖工作簿依赖占位地址和业务表，目标部署需补各启用格式、对象存储和接收端。缺件、重复与迟到、超限前后、错误哈希、半成品缺失用实际输入核对。 |
| 权限与同名数据 | 已有四角色、RLS 及跨租户夹具 | 为实际候选准备两租户同编码和不同身份对象，逐行核查翻页、导出、重连、快速切租户及写拒绝的无副作用结果。 |
| 时间、并发、失效 | 本地真实 PG 和部分运行时故障夹具覆盖相应时序 | 把时间触发、业务日、分支输入与真实依赖交错纳入本轮记录。每例保存失败前后状态、尝试编号、对象 ID 和清理结果。 |
| 存量、规模、环境 | 有空库迁移、局部真实依赖演练和本机 10 万注入画像 | 使用脱敏旧库和目标分布、SLO、实际拓扑签收，覆盖孤儿和热冷数据、偏斜/热点、排空及回退。 |

文件字节、对象 ID、业务行和原始回执应形成独立预期。fixture 本身由测试实现生成时，需要额外固定期望值或外部只读对账。SQL 可准备等待态、历史行和冲突数据，实际验收动作仍从浏览器、HTTP、真实调度或 Worker 发起。

## 原始审查执行记录

- `bash scripts/ci/check-e2e-shard-coverage.sh` 通过，两条 workflow 均登记 58 个后端 E2E 类。
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s test-data/tenant-config-packages/coverage-examples -p 'test_coverage.py' -v` 通过 1 项，检查三个覆盖包的字段和拓扑。另用 `shasum -a 256` 记录包哈希，Python `zipfile.testzip()` 核对 7/7 个 XLSX 的容器完整性及 workbook 入口。
- 前端 `E2E_SKIP_GLOBAL_SETUP=1 npm run test:e2e:all -- --list --project=chromium --reporter=list` 复现收集失败。传入文件过滤 `'\.spec\.ts$'` 后收集成功，1,078 个用例、184 文件和 6 个发布标记。原始审查仅做收集。
- GitHub 核对两仓主干、Full CI、历史 Staging Gate、Deployments 及后端失败分片日志。没有在本轮执行全量回归、真实租户写入、部署、压测或故障演练。

下一阶段按[32 个场景组清单](../plans/full-scenario-acceptance-plan-2026-12-04.md)执行，仅对实际通过并留证的子场景签收。

## 2026-12-04 三项问题处理记录

| 项目 | 处理与证据 | 仍需签收 |
|---|---|---|
| 全量收集 | 前端 `04a34fe1d` 限定主 Playwright 配置为 `e2e/**/*.spec.ts`。`E2E_SKIP_GLOBAL_SETUP=1 npm run test:e2e:all -- --list --project=chromium --reporter=list` 正常入口退出 0，收集 184 文件、1,078 个用例，含 6 个发布必验。启用 `CROSS_BROWSER=1` 后 `@cross-browser` 收集 548 个项目用例。代理夹具的 Vitest 命令 `npm run test:unit -- e2e/fixtures/runtime-progress/throttledObjectProxy.test.ts` 通过 1/1。[前端 PR #436](https://github.com/pinpols/batch-console/pull/436) | A02 在配对候选实际执行并核对报告、必验用例与跳过原因。 |
| 配置包定位与证据 | 选择文件、上传预检及刷新预检使用现有 i18n 词条。必验用例核对确认框目标租户与文件、上传实际租户、应用作业计数及独立查询回读。隔离 Vite 和模拟 API 上运行 `excel-import.spec.ts` 的选择文件、初态、冲突及应用链路，Chromium 4/4 通过。前端提交门禁通过。[验收矩阵更新](https://github.com/pinpols/batch-console/blob/04a34fe1dfd3d8688a3d2451a111674d36a13412/docs/testing/release-acceptance-matrix.md) | A09 在真实目标环境重复执行三个租户及异常矩阵。ta 的作业回读可核对种子包配置，已存在的同名作业仍需结合差异样本对账。 |
| 后端 E2E 15 | 同一 `a694ecc04` 上定向复跑该分片，19 项通过、0 失败、0 错误、0 跳过，用例完整性检查通过。第 2 次 Full CI 汇总成功。本次以同提交复跑补齐测试证据，CI 配置沿用原方案。[首次失败](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/job/144875025136) · [成功分片](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/job/144976427822) · [Full CI 第 2 次运行](https://github.com/pinpols/file-batch-system/actions/runs/47283375400/attempts/2) | A02 仍需联合候选的必需门禁结果。 |
