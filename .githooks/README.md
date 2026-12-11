# Project-level Git Hooks

## 启用（每人 clone 后跑一次）

```bash
git config core.hooksPath .githooks
```

## 当前 hook

### `pre-commit` — 暂存区按需轻量门禁

每次 `git commit` 前，按暂存文件范围运行所有适用检查；一个检查失败不会阻止其他独立检查继续，最后集中列出失败门禁：
1. 始终检查暂存区空白错误和冲突标记
2. Spotless 只格式化并重新暂存本次暂存的 Java 文件。同一路径有未暂存改动时，先处理部分暂存再提交
3. Shell 变更执行 `bash -n` 和 ShellCheck warning 零容忍
4. Workflow / composite action 变更执行 actionlint
5. 文档、脚本分别执行结构和登记守护；仓库卫生守护始终执行

变更范围复用 `scripts/ci/detect-change-scope.py --staged`，门禁分组为 `hygiene`、`quality`、`docs`、`config`、`supply-chain` 和 `governance`。支持全局、分组、单门禁模式开关（总开关关闭 > 单门禁 > 分组 > 全局 > 默认阻断）；例如 `BATCH_GATE_GROUP_MODES='quality=report,docs=ignore' git commit`。`report` 会实际执行并汇总失败但不阻断，`ignore` 不执行对应检查。仅对明确选定的本地 hook 使用这些模式；CI required checks 必须阻断。

Mapper XML 变更在按索引创建的独立临时 worktree 中执行状态写入守卫。其他 Maven 单测、Helm、Zizmor、镜像和依赖扫描保留在 pre-push / CI。

### `pre-push` — 跨提交汇总与重型预检（与 `pre-commit` 零重叠）

每次 `git push` 前执行 `scripts/local/pre-push-sdk-checks.sh`，按当前分支相对 `origin/main` 的总 diff 预检跨提交汇总与重型 CI 失败项；已在 `pre-commit` 前移并由 `pr-gate.yml` 强制阻断的秒级静态检查（配置默认值、Helm、功能开关、配置登记表、`.env` 安全、SDK 配置一致性、ShellCheck、Java FQN 等）不在 `pre-push` 重复执行。独立检查尽量完整执行，包含 clean compile，末尾汇总所有失败；环境缺失或参数错误等无法继续的前置问题会直接终止：

变更范围使用共同祖先作为同一分类器的 `--base` 输入。无法计算分支差异时中止并提示同步或传入 `--base`。Java 静态与治理检查均仅在涉及 `.java`（或对应守卫/Maven 入口）改动时执行，不因文档或 workflow 改动触发 Java 钩子。统一分组为 `local-pre-push`，支持上述模式开关。

1. 拒绝直接推送 `main` / `master`
2. 涉及 Java 改动时：检查新增生产 Java 空值判断（`EmptyChecks`）、控制流可读性、基础设施抽象边界、直连客户端边界与新增行编码反例
3. readiness 文档、Trivy ignore、运行时配置边界、测试配置事实来源、Changelog 与 Java 可读性清单保持同步
4. 一次性 detached worktree 先执行命中的完整架构/约定守卫。已由该构建编译的模块复用结果，其余以实际 POM 路径执行 `clean test-compile -am`。根 POM、Wrapper 或未知 Java 归属触发完整根 reactor，`load-tests` 独立编译。
5. Java、POM 或相关 CI 路由变更执行全部 `*ArchTest` / `*ConventionTest`。重推同一提交可复用专用工作树的编译产物，报告仍需重新生成。切换提交、变更 Maven 输入或设置 `BATCH_PRE_PUSH_CLEAN=1` 时执行完整清理和编译。

pre-push 通过统一门禁执行器，分组为 `local-pre-push`，支持 `BATCH_GATE_MODE`、
`BATCH_GATE_GROUP_MODES`、`BATCH_GATE_MODES` 和 `BATCH_GATE_ENABLED`。报告模式仍运行检查并输出实际退出码；忽略模式不执行检查；默认阻断。

本机依赖：`python3`、JDK；提交 Shell 变更需 `shellcheck`，提交 Workflow 变更需 `actionlint`。
`--skip-build` 同时跳过 clean compile 和 Java 治理测试，仅用于快速人工预检；正式 push 不应使用。

若 `git config --show-origin --get core.hooksPath` 仍指向 `.git/hooks` 的旧复制脚本，重新执行
`git config core.hooksPath .githooks`；仓库不维护复制到 `.git/hooks` 后产生的漂移副本。

> **跳过 hook**（不推荐）：`git commit --no-verify`
>
> **显式忽略本地 pre-push**（不推荐）：`BATCH_GATE_GROUP_MODES=local-pre-push=ignore git push`

## 脚本与配套 SQL 索引

本表登记本目录的执行入口、公共模块及配套 SQL；测试代码通过测试命令执行。新增、移动或删除资产时同步跳转和用途，SQL 正文保持独立维护。

| 文件 | 用途 / 调用归属 |
|---|---|
| [pre-commit](pre-commit) | 在提交前执行本仓库暂存变更的轻量质量门禁。 |
| [pre-push](pre-push) | 在推送前执行本仓库的分域构建与质量检查。 |
