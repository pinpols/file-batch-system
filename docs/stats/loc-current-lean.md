# 精简代码量统计 — 当前快照

> 口径：git 跟踪文件；排除 `docs/`、构建产物、生成物、依赖目录和 Flyway migration；主指标为 **Lean logical LOC**，用语句/块/配置项计数削弱格式化换行带来的膨胀。生成来源：HEAD `bbdc67969`。

## 总览

| Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---:|---:|---:|---:|
| 6,458 | 842,648 | 445,893 | 52.9% |

## 按用途

| Group | Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---|---:|---:|---:|---:|
| test | 1,986 | 418,484 | 229,943 | 54.9% |
| prod | 3,543 | 333,519 | 159,599 | 47.9% |
| script | 749 | 71,333 | 43,740 | 61.3% |
| config | 68 | 10,434 | 7,815 | 74.9% |
| infra-config | 35 | 6,265 | 4,557 | 72.7% |
| sql | 77 | 2,613 | 239 | 9.1% |

## 按语言

| Language | Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---|---:|---:|---:|---:|
| Java | 4,871 | 651,684 | 349,653 | 53.7% |
| Python | 362 | 55,776 | 30,745 | 55.1% |
| Shell | 221 | 36,575 | 28,963 | 79.2% |
| YAML | 110 | 15,260 | 11,816 | 77.4% |
| XML | 225 | 32,131 | 9,549 | 29.7% |
| TypeScript | 42 | 8,942 | 4,743 | 53.0% |
| Rust | 24 | 10,096 | 3,621 | 35.9% |
| Properties | 5 | 3,211 | 2,671 | 83.2% |
| SQL | 553 | 19,911 | 2,238 | 11.2% |
| Go | 37 | 8,709 | 1,662 | 19.1% |
| TOML | 8 | 353 | 232 | 65.7% |

## 最大文件（按 Lean logical LOC）

| File | Group | Language | Physical LOC | Lean logical LOC |
|---|---|---|---:|---:|
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/WorkflowOccurrenceCatchUpApprovalE2eIT.java` | test | Java | 7,466 | 3,288 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/JobNodeDispatchIntegrationTest.java` | test | Java | 6,255 | 2,812 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/WorkerReportLostAfterBusinessCommitE2eIT.java` | test | Java | 4,815 | 2,606 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/BatchDayMetricsMapperIntegrationTest.java` | test | Java | 3,611 | 1,790 |
| `batch-trigger/src/test/java/io/github/pinpols/batch/trigger/integration/TriggerServiceIntegrationTest.java` | test | Java | 2,638 | 1,458 |
| `deploy/docker/observability/prometheus-batch-rules.yml` | config | YAML | 1,685 | 1,415 |
| `helm/batch-platform/files/prometheus-batch-rules.yml` | infra-config | YAML | 1,685 | 1,415 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/SelfServiceJobCompensationHttpE2eIT.java` | test | Java | 2,780 | 1,389 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/ConsoleTenantConfigPackageExcelUploadIntegrationTest.java` | test | Java | 2,984 | 1,346 |
| `load-tests/scripts/run-p2-capacity-profile.sh` | script | Shell | 1,461 | 1,336 |
| `batch-common/src/main/resources/messages.properties` | prod | Properties | 1,595 | 1,335 |
| `batch-common/src/main/resources/messages_zh_CN.properties` | prod | Properties | 1,593 | 1,335 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/RetryExecutionClosureIntegrationTest.java` | test | Java | 2,129 | 1,170 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/infrastructure/sensor/WorkflowSensorApplicationContextRestartIntegrationTest.java` | test | Java | 2,474 | 1,081 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/StaleWorkerReportFenceE2eIT.java` | test | Java | 2,009 | 1,014 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/DispatchPipelineE2eIT.java` | test | Java | 1,968 | 988 |
| `batch-worker/import/src/test/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanPersistenceIntegrationTest.java` | test | Java | 1,487 | 955 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/TenantConfigBatchInitStrictAtomicityIntegrationTest.java` | test | Java | 1,547 | 951 |
| `load-tests/scripts/run-control-plane-worker-benchmark.sh` | script | Shell | 1,031 | 940 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/TenantConfigDependencyRlsIntegrationTest.java` | test | Java | 1,776 | 927 |

## 复跑

```bash
python3.12 scripts/dev/lean-loc-report.py --write docs/stats/loc-current-lean.md
```

## 注意

- 这个口径不是编译器 AST 精确复杂度，只是比 `wc -l` 更接近“维护体量”的工程统计。
- Java/Go/Rust/TypeScript 按分号、声明块和注解近似计数；链式调用和多行参数列表通常只算 1 个语句。
- Python 使用 `ast` 语句节点计数；SQL 按语句计数；YAML/XML 按配置项/标签计数。
- `docs/` 和 `db/migration/` 不进入主指标，避免文档、历史迁移和机器生成文件把代码体量撑大。
