---
name: local-console-demo
description: 准备并长期保留本机开发环境 Console 的合法演示数据，查看页面、真实运行、任务进度与 Trace，核验页面样本，或按演示租户精确清理。用户提到开发环境每个页面有数据、一键造数、重复查看、切换或清理演示数据时使用。
---

# 本机 Console 演示数据

使用现有配置包与真实业务入口。会触发外部依赖的场景先核对本机隔离、输入和产物归属。

## 操作

从仓库根目录执行。以 [本机开发手册](../../../docs/runbook/local-development.md) 核对 Console、Vite 和 Worker。只用自有 `dev-console-demo` 租户或规则允许的专属后缀，在已获授权的本机开发环境准备。用户要求保留已有演示时，复用回执并切换到对应租户。

```bash
python3 scripts/local/console-demo.py prepare --allow-local-bypass
python3 scripts/local/console-demo.py run --allow-local-bypass
python3 scripts/local/console-demo.py verify --allow-local-bypass
node scripts/local/console-demo-pages.cjs --all-menus --report build/console-demo/dev-console-demo/pages.json
```

- 本机确实启用了认证 bypass 才传 `--allow-local-bypass`，否则 Python 入口使用现有管理员凭据交互登录。浏览器巡检命令适用于启用了本机 bypass 的 Vite 开发入口。自动运行的作业只执行 `SELECT 1`，回执按原请求身份复用。
- 打开 Console，切换到演示租户，从定义、运行列表进入同一对象的详情和 Trace。想再看实时进度时用浏览器手动触发 `DEMO_CHECK`，保留新的请求和运行身份。
- 用页面报告区分 `sample-verified`、`rows-observed`、`needs-page-check`、`error`。菜单巡检给出当前账号菜单的分母。结合实际路由、动态详情、关键页签、移动端及角色补查清单。逐个记录数据键、可执行操作、持久化或回执。通用菜单巡检成功不等于每页都已有数据或操作证据。
- 文件、其他 Worker、审批、调度失败与外部收件场景按[演示方案](../../../docs/plans/local-console-demo-data-2026-12-04.md)及[三租户覆盖验收参考](../acceptance-validation/references/tenant-coverage-packages.md)复用现有 fixture 和正式入口。扩充前确认样本的目标租户、业务输入及产物清理方法。当前自动准备的范围是手动 Atomic 工作流与基础配置。
- 查看与保留可以反复执行。用户明确要求删除这一演示租户时，先运行 `clean` 查看范围，再按确认的同一租户执行 `clean --apply`。清理正在运行、注册了调度、存在文件或归属不明的场景需要先收尾。业务表和文件存储的其他演示样本需已有独立清理记录。认证和管理审计保留。

```bash
python3 scripts/local/console-demo.py clean --allow-local-bypass
python3 scripts/local/console-demo.py clean --allow-local-bypass --apply
```

输出实际租户、运行和 Trace ID、可打开的页面、场景覆盖与未验项目。命令及限制见 [本地脚本索引](../../../scripts/local/README.md)。
