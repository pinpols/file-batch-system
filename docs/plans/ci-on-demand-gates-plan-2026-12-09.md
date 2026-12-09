# 本地钩子与 CI 门禁按需触发方案

基线为后端主干 `0d2b621d8` 和草稿 PR #1547 的 `81bffa71d`，核查日期为 2026-12-09。阶段 1–3 已有本地实现，代码复核确认仍有阻断项。阶段 4 的 CI P50/P95 对照待远端运行。范围包括后端提交、推送钩子及 GitHub PR、Full、Staging 门禁。

## 现状

| 入口 | 已有能力 | 仍需收口 |
|---|---|---|
| `pre-commit` | 根据暂存路径分类。Shell、部分 Java 检查使用文件列表，纯文档走文档门禁。 | 有 Java 文件就调用根 reactor 的 `spotless:apply`，随后把暂存过的 Java 路径整文件重新加入索引。只暂存删除时会在分类前退出。脚本或 workflow 变更会调用两次 Actions SHA 检查，普通 YAML 也会触发业务配置默认值和开关检查。 |
| `pre-push` | 根据目标基线与当前提交的共同祖先选择范围，Maven 检查用隔离工作树。纯文档不会启动 Maven，发生 Java 相关变更仍走治理测试。 | 钩子读取待推送 ref 保护主干，后续用当前 `HEAD` 计算差异并构建。轻量入口对非空差异总会启动一组脚本，其中部分扫描全仓。只改 Mapper XML 时，本地没有明确调度 Mapper 状态写入测试，PR 因所属模块分片会运行 Java 治理。 |
| PR Gate | 统一分类器输出变更域与四个测试分片。Console 源码只选 Console 分片；共享模块、迁移和未知路径保守选全部；纯 workflow 文件跳过 Java 静态分析。 | Java 架构和规约 job 使用 `unit-required || ci`，因此纯 workflow 或普通 CI 检查脚本变更也会触发 Maven；Java 静态分析命中时运行全 reactor。治理 job 由 `unit-it-b2` 汇总，当前汇总允许治理 job 为 `skipped`，没有独立的预期运行标志可据以区别条件跳过和漏跑。 |
| Full / Staging | Full 主干 push 排除列明的路径，一旦触发执行全量；每周与手动执行保留完整覆盖。Staging 手动执行治理与全量 E2E。 | 保留作为 PR 选测的回归校验层。E2E 分片要维持长耗时、故障恢复隔离与重试预算，需要实测后调整。 |

自动发现治理模块和按需触发是两件事。PR #1547 通过 Git 源码生成 Maven 治理模块列表；命中入口后仍会执行当前全部治理测试。核查时 PR 为草稿，GitHub 的 `pr-gate-scope` 成功，`static-checks` 跳过。主干尚未包含该 PR。当前主干有 8 个必需检查，包括后端范围探测、`static-checks`、`security-scan`、3 个 unit 聚合检查及 2 个 SDK 检查。见 [PR #1547](https://github.com/pinpols/file-batch-system/pull/1547) 和 [该提交的 PR Gate](https://github.com/pinpols/file-batch-system/actions/runs/48198734191)。

## 实施顺序与验收

| 阶段 | 变更 | 验收 |
|---|---|---|
| 1 · 输入正确性 | 提交以 Git 索引为准。将格式化限定到暂存 Java，保留同路径未暂存差异；无法安全回写时明确失败并提示处置。触发识别覆盖新增、修改、删除及跨域改名的两端。推送逐个读取实际待推 SHA，按远端与目标分支确定比较基线。同一待推 SHA 和同一基线可复用当次校验。 | 局部暂存、未暂存相邻修改、删除、跨模块改名、推未检出分支、多 ref、首次推送、缺失基线都覆盖。验证实际读取的 Git 快照、未暂存差异、输出的触发原因和退出码。分支保护及生成物暂存规则继续验证。 |
| 2 · 去重与收窄 | 删除同次提交的重复 Actions SHA 检查。区分 workflow、应用配置、Helm 和普通脚本；脚本自测由变更脚本、测试与共享 helper 的关系选择。提交阶段只执行命中的快速校验，确有跨文件契约的检查在触发后扫描完整输入。 | 纯文档不启动 Maven 或代码检查，纯 workflow 不调用应用配置守卫，单个脚本变更只跑相关自测；变更共享 helper 时执行全部直接消费者自测。同一门禁同一输入每次最多运行一次。 |
| 3 · 共用门禁选择 | 沿用 `detect-change-scope.py` 的统一输入，在现有门禁入口表达需要执行的检查及触发原因，由两类钩子与 PR 复用。区分 Java 生产改动、测试改动、Mapper、治理规则、构建输入与共享资源。全仓型守卫仍按契约输入范围执行。聚合 job 根据治理是否应运行校验子 job 及报告。 | Mapper 写入违规能在适用入口被拦，合法 WHERE 放行。治理规则、迁移、POM、共享 fixture、未知路径不能漏检。模拟预期执行但被跳过时，必需聚合检查必须失败。确认八个必需检查名与权限配置稳定。 |
| 4 · 性能校准与发布 | 先并行记录新旧选择结果，再仅对已证明无漏检的场景收窄编译或治理范围。普通单测和 E2E 的分片调整用测试报告的时间数据验证，Full、Staging 和每周全量继续校验。 | 同一 SHA、相同 Maven/工具版本和缓存状态，分别比较提交、推送、PR 的 P50/P95。拆分排队、环境准备、编译、扫描与测试执行时间。每个应执行的用例都需有真实报告。若触发一致性或覆盖下降，按阶段撤回收窄规则。 |

首轮对照场景为纯文档、仅 workflow、治理脚本、Console Java、Mapper XML、共享 Java、POM、迁移和未知路径。任何无法计算的 Git 基线应报错，通过已知输入识别出的未知文件类型沿用保守路由。需要证明性能收益后再确定目标耗时。

## 核查证据

- `python3 -m unittest scripts/ci/tests/test_detect_change_scope.py` 通过 30 例。额外输入 11 种代表路径核对分片与变更域，其中纯文档和纯 workflow 均不选 unit 分片，Console Java 只选 Console，Dispatch Mapper XML 选择 B1，`batch-test-support`、迁移、POM 和未知文件选择全部分片。
- 临时 Git 仓库用真实 `.githooks/pre-push` 和记录入参的替身验证，传入未检出分支的待推 SHA 时，后级仍读取当前 `HEAD`。临时索引使用现行 `git add` 循环，验证部分暂存 Java 的后续未暂存修改被纳入索引。没有在业务仓库执行提交或推送复现。
- #1547 第二次提交钩子日志记录同一 `PRE_COMMIT_ACTION_PINNING` 实际执行两次。该 PR 推送前的隔离 Java 治理构建耗时 3 分 06 秒，属于该提交的一次构建样本。尚未取得纯文档推送或同条件的优化后耗时样本。
- 用 `gh api repos/pinpols/file-batch-system/rules/branches/main` 核对必需检查，使用 `gh pr view 1547` 核对草稿状态及实际检查结果。

执行和维护入口见 [CI 运行手册](../runbook/ci.md)、[CI 脚本说明](../../scripts/ci/README.md) 与 [已有 CI 耗时优化记录](../verifications/ci-gate-runtime-optimization-2026-10-07.md)。

## 实施状态（2026-12-09）

| 阶段 | 状态 | 实现与验证 |
|---|---|---|
| 1 输入正确性 | 已实施（复核后加固） | pre-commit 以索引为准：包含删除与 `--no-renames` 两侧、部分暂存 Java 明确失败并提示处置、Spotless 按暂存 Java 所属模块限定；pre-push 按 stdin 每条 ref 读取待推 SHA 与远端基线，新分支用 `origin/main` 共同祖先，多 ref 去重。`scripts/ci/tests/test_git_hooks.py` 7 例覆盖推未检出分支、多 ref、首次推送、缺失基线、部分暂存、完整暂存与改名/删除；推送静态检查统一在待推提交隔离快照中执行 |
| 2 去重与收窄 | 已实施（复核后加固） | 删除重复 Actions SHA 检查；workflow 文件不再触发应用配置默认值、功能开关与脚本自测；脚本自测按脚本↔测试映射和共享 helper 消费者选择；Mapper XML 变更在提交阶段运行状态写入守卫 |
| 3 共用门禁选择 | 部分实施（复核后加固） | PR 新增 `governance-required` 输出（含治理执行器、清单检查器和共享构建 Action），`java-governance` 不再因 `ci` 范围启动；聚合 job 区分“应跑 skipped”与“漏跑”；Java 静态质量仅由 `java/maven` 触发。统一分类器已为钩子与 PR 共用，Mapper/迁移/共享 fixture 的完整矩阵仍由 PR 分片覆盖 |
| 4 性能校准 | 局部样本 | 纯 workflow 提交钩子 14 秒且未启动 Maven（旧路径会进入 Java 分支）；当前分支真实 pre-push 样本 2 分 02 秒；CI P50/P95、排队与分片耗时待 PR 与 Full CI 数据 |

剩余：Full/Staging 与每周全量的对照、治理 job 的按需子集（当前命中后仍跑全部治理测试）、PR 分片耗时校准。

2026-12-09 代码复核后，阶段 1–3 仍需整改。实际待推 SHA 尚未贯通部分静态门禁，Mapper 检查仍存在快照和路由缺口，旧钩子回归确认失败。具体触发条件和关闭标准见 [代码复核](../review/ci-on-demand-gates-code-review-2026-12-09.md)。
