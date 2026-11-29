# 对象存储不可用故障模式表与本地实容器演练记录（2026-11-29）

本轮与同日收口的 [Redis 故障演练记录](redis-fault-drill-2026-11-29.md) 同模式，基于本地 Temurin 21 + Testcontainers（MinIO `bitnamilegacy/minio:2025.7.23-debian-12-r1`、Toxiproxy `2.5.0`、PostgreSQL 17.11、Kafka、Valkey）执行对象存储停机与网络超时故障注入，实测上传、下载、健康探针与 Export 产物存储/登记及恢复重跑链路。**本地容器演练不等同于 staging/生产多节点对象存储（OSS/COS/Ceph/MinIO 集群）长稳或大文件分片演练。**

## 1. 对象存储故障模式表（按路径与代码事实）

| 路径 / 组件 | 对象存储不可用 / 超时时行为 | 降级策略与恢复边界 | 代码与实测证据 |
|---|---|---|---|
| **`S3ObjectStore` 上传/下载/元信息**（`put` / `get` / `getFrom` / `statSize` / `exists`） | 连接被拒/重置或超过 `connectTimeoutMs` / `readTimeoutMs` 时，全部统一映射并抛出 `ObjectStoreException`；`exists()` 仅对 404/`NoSuchKeyException` 返回 `false`，连接/超时故障严格 fail-closed 抛异常，不误判对象不存在 | fail-closed；依赖 `S3AutoConfiguration` 有界超时与重试上限；网络恢复后原对象可读、新上传立即恢复 | `ObjectStoreFaultDrillChaosIT`（停机 + 超时实容器混沌通过）、`S3ObjectStoreTest`（9/9）、`S3ObjectStoreExceptionMappingTest` |
| **`S3HealthIndicator` 就绪探针**（`headBucket`） | 停机或响应超时期间返回 `Status.DOWN`（带 `bucket` 与异常明细）；对象存储恢复后自动回到 `Status.UP` | 仅纳入 readiness 摘流，不纳入 liveness，避免对象存储抖动引发 JVM 反复重启 | `ObjectStoreFaultDrillChaosIT`（停机与超时探针翻转/恢复实测通过） |
| **`ObjectStoreStartupCheck` 启动自检** | 启动时探针读写/长度/预签名失败直接 fail-fast 阻断启动；探针清理失败仅记 WARN 不阻断 | 防止带坏凭据或不可达对象存储的实例上线 | `ObjectStoreStartupCheckTest`（实测通过） |
| **Export `StoreStep` → `RegisterStep` 产物上传与登记** | 对象存储停机期间 `StoreStep` 返回 `EXPORT_STORE_FAILED`（`error.export.store.failed`），不删除本地已生成临时文件，不写入 `batch.file_record` 脏登记；恢复后重跑 `StoreStep` + `RegisterStep` 完成上传、SHA-256 校验与入库，二次重跑幂等复用已登记产物（不覆盖对象、不重复建行） | 严格“先对象落盘校验、后数据库登记”；恢复后重跑幂等收敛 | `ObjectStoreFaultDrillChaosIT#shouldFailExportStoreWithoutDirtyRegistrationAndConvergeAfterRecovery`（实容器 PostgreSQL + MinIO 通过） |
| **Export 全链路不可达死信收敛**（既有 E2E） | Endpoint 持续不可达时，Orchestrator 按重试策略重排队，预算耗尽后分片落 `batch.dead_letter_task` 终态 | 故障可观测、不静默丢任务；恢复后可人工/运维重放 | `ExportStorageFailureE2eIT`（代码基线既有 E2E，本轮未重跑） |

## 2. 本轮实容器演练结果（2026-11-29）

基线：`origin/main` `03d4ca106`（分支 `fix/object-store-drill-and-sdk-parity`）。本轮在 `AbstractChaosIntegrationTest` 中补齐 `ProxyTarget.OBJECT_STORE`（Toxiproxy 代理 MinIO 容器端点），并新增 `ObjectStoreFaultDrillChaosIT`。

| 演练项 | 测试类 | 结果 | 验证内容 |
|---|---|---|---|
| 对象存储停机 / 超时与 Export 登记恢复混沌演练 | `ObjectStoreFaultDrillChaosIT` | **3/3 通过**（0 失败 / 0 跳过） | ① `withDown(OBJECT_STORE)` 停机下 `put/get/getFrom/statSize/exists` 全量 fail-closed、探针 `UP→DOWN→UP`、恢复后原对象完整可读；② `withLatency(OBJECT_STORE, 3s)` 超过 `socketTimeout=600ms` 时上传/下载在 5s 内有界失败并可恢复；③ 停机时 `StoreStep` 失败且 `batch.file_record=0`、保留本地文件，恢复后 `StoreStep→RegisterStep` 落库且二次重跑幂等复用 |
| S3 适配层契约与启动/异常映射回归 | `S3ObjectStoreTest`、`S3ObjectStoreExceptionMappingTest`、`ObjectStoreStartupCheckTest` | **全部通过**（`S3ObjectStoreTest` 9/9 + `batch-common` 单元通过） | 真实 MinIO 容器往返读写、偏移读、分页、批量删、命名空间隔离与异常映射/启动探针回归 |

执行命令：

```bash
./mvnw -o -ntp -pl batch-worker/export -am \
  -Dtest=ObjectStoreFaultDrillChaosIT \
  -Dsurefire.failIfNoSpecifiedTests=false test

./mvnw -o -ntp -pl batch-common,batch-test-support -am \
  -Dtest=S3ObjectStoreExceptionMappingTest,ObjectStoreStartupCheckTest,S3ObjectStoreTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 3. 仍需目标环境验证的边界

- 大文件分片上传（multipart ≥ 5MB）中途断连后 `abortMultipartUpload` 在不同 S3 兼容后端（AWS S3 / 阿里云 OSS / Ceph RGW / RustFS / SeaweedFS）上的残留分片清理与生命周期规则，仍需目标后端实测；
- 真实多节点环境中对象存储故障期间的 K8s readiness 摘流时序、Console 预签名直传/下载超时体验及告警送达，仍待 staging 环境联合演练。
