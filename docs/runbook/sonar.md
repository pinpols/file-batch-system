# SonarQube 扫描与门禁（SOP）

> 用 SonarQube 建立静态质量基线：Bug / Vulnerability / Code Smell / 覆盖率 / 重复率。
> 本地一键扫描出报告；CI 在 GitHub runner 上使用临时 SonarQube 容器扫描。

## 1. 覆盖范围

- 只扫 Maven reactor 的 Java 模块（命令统一带 `--projects '!batch-e2e-tests'`，e2e 模块不参与）。
- 覆盖率数据来自 JaCoCo XML（仓库 Maven Wrapper 与 POM 对齐至 JaCoCo `0.8.15`）。
- 质量配置：以 Sonar Way 为底复制出自定义 profile **「Batch Platform Sonar Way」**，唯一定制是 S3776 认知复杂度阈值 15 → 20（避免把 CC 16-21 的轻度越限当作必须重构项）。

## 2. 本地扫描

### 前置条件

- `docker`、Java 21 JDK、可执行的仓库 Maven Wrapper `./mvnw`、`curl`、Python 3（默认找 `python3`，可用 `PYTHON_BIN` 或 `PYTHON` 覆盖）；无需单独安装 Maven
- 首次运行会按脚本内已验证的 SonarQube digest 启动容器（端口 9001，可用 `SONAR_PORT` 覆盖）；升级时通过 `SONAR_IMAGE` 显式指定并验证后再更新默认 digest

### 命令

```bash
./scripts/dev/sonar-scan.sh --full        # 全量：先跑测试 + JaCoCo，再扫描（默认模式）
./scripts/dev/sonar-scan.sh --incremental # 只编译不跑测试，以 origin/main 为基线导出变更行报告
./scripts/dev/sonar-scan.sh --incremental --with-tests # 同时运行测试并刷新 JaCoCo
./scripts/dev/sonar-scan.sh --incremental --base-ref <ref> # 指定增量基线
./scripts/dev/sonar-scan.sh --incremental --base-ref HEAD  # 只看当前未提交/未跟踪变更
./scripts/dev/sonar-scan.sh --skip-build  # 跳过构建，复用已有 target/site/jacoco/jacoco.xml
./scripts/dev/sonar-scan.sh --stop        # 停止并删除 SonarQube 容器
```

脚本内置流程：起容器 → 等待 UP → 生成一次性分析 token → 应用自定义 quality profile → 跑分析 → 导出报告。token 通过 `SONAR_TOKEN` 环境变量传给 Maven，不作为命令行参数暴露；在脚本退出时（包括失败退出）撤销。Sonar 容器按本地开发约定保留，需手动清理时执行 `--stop`。

无 Java、Maven 或 Sonar 分析输入变化时，普通增量命令在启动 Docker 前返回 `SONAR_NO_INPUT_CHANGES`，状态为跳过。范围包括提交、未提交和未跟踪的分析输入。显式请求全量、`--with-tests` 或 `--quality-gate` 时按原流程执行。

`--incremental` 不会裁剪 Sonar 的静态分析上下文：它只执行全 reactor 的 `test-compile`，不运行测试，然后以 Git merge-base 到当前工作树的新增/修改 Java 行过滤报告。增量模式使用独立项目键 `<projectKey>-incremental`，且不采集覆盖率，避免污染全量项目的 JaCoCo 基线。需要同时验证覆盖率时显式增加 `--with-tests`。

Java PR 的本地审阅按需运行增量模式，并检查变更行 issues 与待审 Security Hotspots。它仍会分析完整 Maven reactor，再按 Git 变更行生成增量报告，不是只分析改动文件。Sonar CI 工作流不在 PR 上执行；它在 `main` 相关变更、符合变更条件的夜间和手动 `main` dispatch 时执行。CodeQL 是独立工作流，PR 扫描不能表述成 Sonar PR 分析。是否属于 required check 以仓库 Ruleset 为准；未触发的夜间 job 不算扫描通过。

增量文件集同时覆盖分支提交、暂存/未暂存修改和未跟踪 Java 文件。基线默认是 `origin/main`，也可用 `SONAR_BASE_REF` 或 `--base-ref` 覆盖。

### 输出

| 产物 | 内容 |
|---|---|
| `reports/sonar/<timestamp>/sonar-report.md` | 摘要：整体指标（NCLOC / Bug / Vulnerability / Security Hotspot / Code Smell / 技术债 / 重复率 / 覆盖率）+ 各模块 BLOCKER~INFO 分布 + BLOCKER 明细 |
| `reports/sonar/<timestamp>/sonar-report.csv` | 全量 issue 明细（severity / type / 组件 / 行号 / 规则 / 描述 / 状态 / effort） |
| `reports/sonar/<timestamp>/sonar-incremental-report.md` | 增量模式摘要，仅统计 Git 变更行上的 OPEN Issue 与待审 Security Hotspot |
| `reports/sonar/<timestamp>/sonar-incremental-report.csv` | 增量 OPEN Issue 明细 |
| `reports/sonar/<timestamp>/sonar-incremental-hotspots.csv` | 增量待审 Security Hotspot 明细 |
| `reports/sonar/<timestamp>/sonar-changed-lines.json` | 增量基线、merge-base 和文件行区间，供审计复核 |
| `reports/sonar/latest` | 软链，始终指向最近一次扫描 |

报告目录是本地产物（gitignored），不提交；需要留档时把关键结果整理到 `docs/audit/sonar-full-scan-YYYY-MM-DD.md`（静态扫描/整改审计）；独立构建测试验收放 `docs/verifications/`（仓库已有多份历史快照）。

### 报告标注（triage）

```bash
./scripts/dev/annotate-sonar-report.py
```

读取 `reports/sonar/latest/sonar-report.csv`，为每条 issue 增加 `action`（`FIXED` / `ANNOTATION` / `DEFERRED` / `SKIP_FP` / `SKIP_SPI` / `SKIP_DOMAIN` / `SKIP_THRESHOLD` / `SKIP_BULK` / `KEEP`）和 `note` 两列，输出 `sonar-report-annotated.csv`，便于逐条决策“修 / 延期 / 豁免”。

## 3. CI 扫描

工作流：[`.github/workflows/sonar-gate.yml`](../../.github/workflows/sonar-gate.yml)

- 触发：main Java/构建/Sonar 工具相关变更 push、每日夜间、`workflow_dispatch`。它是独立工作流，不由 Full Gate 调用，也不延迟 Full Gate。手动运行仅允许选择 `main`。Community Build 不支持多分支/PR 分析，因此不配置 `pull_request` 触发；Java PR 仍可运行本地增量扫描。
- 夜间仅在最近 24 小时有 Java、Maven、Sonar 扫描脚本/辅助脚本或该 workflow 改动时执行。
- 每次扫描独立运行 Maven `clean test` 并生成 JaCoCo 报告，不消费 Full Gate 的 artifacts。随后在 GitHub-hosted runner 本机启动固定 digest 的 SonarQube Community Build 容器（6 GiB、3 CPU）。由于该容器每次从空数据库启动，工作流先对当前快照做一次基线分析，再做第二次分析并检查其 Sonar Way Quality Gate；不会把首轮“尚未计算”当成通过，也不放宽空条件校验。Sonar 结果单独报告，不属于 Full Gate 完成条件。
- 每次扫描将新代码定义设为滚动 30 天，并在分析前按项目实际主分支回读验证；创建项目后会显式授予当前 Sonar 管理账号该项目的 `Administer` 权限，因为新建项目不会自动赋予此项目级权限。`fetch-depth: 0` 提供 SCM 历史。门禁还会确认项目绑定了至少一条 Quality Gate 条件，在扫描后确认分析任务完成、Quality Gate 状态为 `OK` 且返回了所有配置条件；空门禁或未完整评估均失败。
- 容器只绑定 runner 的 loopback 地址，并在成功、失败或取消后由 workflow cleanup 删除；数据库无持久卷，不保留 issue 状态、分析历史或项目配置。
- 无需 Sonar token/管理员 secret。Sonar 结果报告作为 workflow artifact 保留 7 天。
- 每次运行都是 main 当前代码快照；滚动 30 天的变更判定依靠 Git SCM 历史，不依靠 Sonar 分析历史。系统不能提供跨提交的 issue 生命周期/趋势，也不执行 PR 分支分析。
- Quality Gate 成功只表示第二次分析使用的临时项目门禁通过；临时项目没有跨运行的 issue 生命周期/趋势。是否属于 required check 以仓库 Ruleset 为准。
- Quality Gate 校验将配置条件与本次分析返回的 metric 逐项对照，并要求整体状态为 `OK`。CI 与默认本地扫描镜像固定为 SonarQube Community Build `24.04`；该版本对小变更的 coverage/duplication 条件均按 `new_lines < 20` 忽略。校验器调用 `api/measures/component` 时请求 `new_lines`、`new_security_hotspots` 及 `additionalFields=period`，并从现代响应的 measure `period.value` 读取新代码证据，同时兼容旧版 `periods[]`。缺失的 coverage/duplication 条件仅在 `new_lines < 20` 时接受，不额外要求 `ignoredConditions=true`，因为该标记与可直接验证的 metric 证据重复且可能与省略条件的响应不一致。没有新增安全热点时也可能不返回热点审查率条件；缺失该条件要求 `new_security_hotspots = 0`。其它缺项、空结果、失败或未知状态仍失败；失败诊断列出缺失条件和对应证据要求。SonarQube Community Build `26.1` 起 coverage 门槛改为 `new_lines_to_cover`，升级镜像时必须同步复核校验器及回归测试。该规则由 `scripts/dev/tests/test_sonar_quality_gate.py` 覆盖。
- 源码中已审核的 Sonar 与其他静态分析抑制项按 [Java suppression 标准](../standards/java-suppression-registry.md)维护；临时 Sonar 服务不做 issue 状态同步。
- Sonar **不替代**现有 PMD / Spotless / SpotBugs / 依赖扫描 / 测试门禁。

## 4. 质量基线参考

- 2026-08-06 本地验收（`docs/archive/verifications/batch-4-ci-coverage-validation-2026-08-06.md`）：Quality Gate `OK`、新代码覆盖率 `83.0%`（门槛 80%）、新代码违规 `0`。
- 历史全量快照：`docs/archive/audit/sonar-full-scan-2026-08-05.md` / `sonar-report-2026-08-06.md`。
- 2026-10-12 全量扫描：SHA `029a75540aee0d9bf7a149bf8049a905ea9390c3`；clean test、14 份 JaCoCo XML 和 Sonar 分析均成功，Sonar 任务 `57ba30ee-b250-4b9e-8d35-a1d6cb581dc3`。Quality Gate **ERROR**，真实失败条件为 `new_violations=108`；新代码覆盖率 `85.4%`、重复率 `0%`。全局 OPEN issue 1,365（Bug 49、Vulnerability 0、Code Smell 1,316、Security Hotspot 0）。报告目录 `reports/sonar/2026-10-12_15-01-53/` 被 git 忽略。该快照不包含后续 null 契约与测试断言修正；这些变更尚无新的全量 Gate 结果。
- 2026-10-12 后续 PR 增量扫描：以最新 `origin/main` 为基线，分析覆盖 13 个 Java 文件，变更行 OPEN issue `0`、待审 hotspot `0`；Sonar 任务 `0c53ed56-d68a-4831-b2c3-8e42fe3fcf73`，报告目录 `reports/sonar/2026-10-12_15-31-59/`。该本地变更行结果不能替代 PR CI，也不更新前一条全量扫描的 Quality Gate 结论。
- 2026-10-12 合入 PR #1226 后的本地增量复核：以 `origin/main` SHA `fa5f53fc75b6adf678ade16945afd47568947ee` 为基线；随后续修复分支扫描 14 个 Java 文件，变更行 OPEN issue `0`、待审 hotspot `0`，Sonar 任务 `0c75fdf3-139b-4d97-948c-063412deeb90`，报告目录 `reports/sonar/2026-10-12_16-42-45/`。该结果只证明该本地工作树的增量变更行通过；没有运行 Quality Gate，也不替代后续 PR CI 或全量 Gate。
- 2026-10-12 后续修复的标准增量扫描：`bash scripts/dev/sonar-scan.sh --incremental --base-ref origin/main`，生产和测试字节码已在扫描前编译；Sonar 任务 `bddf2967-f663-4cad-9557-2838db9db5c4` 为 `SUCCESS`。14 个 Java 变更文件的新增/修改行 OPEN issue `0`、待审 hotspot `0`；30 天新代码周期 OPEN issue 从 86 降至 68（`java:S2259` 由 18 降至 0）。报告目录 `reports/sonar/2026-10-12_17-03-28/`。此命令未启用 `--quality-gate`，不能据此称 Quality Gate 或 PR CI 通过。
- 判定口径：以 **新增代码（new code）** 为准；存量 issue 通过 `annotate-sonar-report.py` 分类标注，不阻塞迭代。

## 5. 常见问题

| 现象 | 处理 |
|---|---|
| 端口 9001 被占用 | `SONAR_PORT=9002 ./scripts/dev/sonar-scan.sh` |
| 容器 3 分钟未就绪 | 脚本会自动打印 `docker logs sonarqube-batch --tail 30`，据此排查镜像拉取 / 内存 |
| 全量模式 `--skip-build` 报 “No JaCoCo XML report found” | 先不带 `--skip-build` 跑一次，或手动执行 `./mvnw clean test org.jacoco:jacoco-maven-plugin:0.8.15:report --projects '!batch-e2e-tests'` |
| 增量模式提示找不到基线 | 先 `git fetch` 对应远端，或通过 `--base-ref <本地可解析 ref>` 指定基线 |
| 报告指标出现 `?` | 服务端分析任务未成功完成，查看脚本输出的 task id 与 `docker logs` |
| 扫描完想清理 | `./scripts/dev/sonar-scan.sh --stop` |

## 6. 维护注意

- S3776 阈值与 profile 绑定逻辑在 `sonar-scan.sh` Step 3.5，改动约定时同步更新脚本注释。
- CI 镜像 digest 与启动、清理方式集中在 `sonar-gate.yml`；本地扫描参数集中在 `sonar-scan.sh`。
- 报告格式变更会同时影响 `sonar-scan.sh` Step 5 的内嵌 Python 导出块和 `annotate-sonar-report.py`。
