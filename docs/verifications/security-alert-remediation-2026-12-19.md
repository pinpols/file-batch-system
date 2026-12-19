# GitHub Security and quality 日志注入告警处置（2026-12-19）

2026-12-19 查询 `pinpols/file-batch-system` 开放告警：Code Scanning 4 条、Dependabot 0 条、Secret Scanning 0 条。4 条均为 CodeQL `java/log-injection`（medium），扫描基线为 `main` 提交 `366267475`。处置流程见[安全扫描手册](../runbook/security-scan.md)。

## 告警与修复

统一复用 `io.github.pinpols.batch.common.logging.LogSanitizer.value`（`String.valueOf(raw).replaceAll("\\R", "_")`，为 CodeQL log-injection 模型识别的净化形态，见 `LogSanitizer` 类注释与 `LogSanitizerTest`）清洗外部字段；已处理的降级异常不再以原始 `Throwable` 附加整栈，统一经 `SwallowedExceptionLogger.summary` 输出去换行、脱敏且限长的单行摘要。保留原日志模板、级别与业务行为。

| 告警 | 位置 | 修改 |
|---|---|---|
| #1484 | `batch-common/src/main/java/io/github/pinpols/batch/common/storage/FilesystemObjectStore.java` `cleanupTemp` | 清理临时文件失败的 WARN 中 `temp` 路径经 `LogSanitizer.value`，异常经 `SwallowedExceptionLogger.summary` |
| #1483 | `batch-common/src/main/java/io/github/pinpols/batch/common/storage/S3ObjectStore.java` `abortMultipart` | 中止分片失败的 WARN 中 `bucket`、`key`、`uploadId` 经 `LogSanitizer.value`，异常经 `SwallowedExceptionLogger.summary` |
| #1482 / #1481 | `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/RedisDiagnosisSnapshotFactStore.java` `save` / `find` | 写入与读取失败的 WARN 中 `redisKey` 经 `LogSanitizer.value`，异常经 `SwallowedExceptionLogger.summary` |

## 行为测试

- `FilesystemObjectStoreTest.shouldLogSanitizedCleanupFailure_whenCopyTempCleanupFails`：复制回退到原子移动不支持且不可写目录阻止临时文件清理时，仍抛出 `ObjectStoreException`，WARN 正文保留净化后的路径与 `AccessDeniedException` 摘要，且不附加原始异常。
- `S3ObjectStoreExceptionMappingTest.shouldLogSanitizedAbortFailure_whenPartUploadAndAbortBothFail`：分片上传与中止分片同时失败时仍传播对象存储异常，WARN 中 `uploadId` 与异常消息换行被清洗且不附加原始异常。
- `RedisDiagnosisSnapshotFactStoreTest`：写入失败吞掉异常、读取失败返回空，两条 WARN 的 Redis key 与异常消息换行均被清洗且不附加原始异常。

## 本地验证

- `./mvnw -o -pl batch-common test -Dtest='FilesystemObjectStoreTest,S3ObjectStoreExceptionMappingTest'`：37 用例通过。
- `./mvnw -o -pl batch-console-api test -Dtest='RedisDiagnosisSnapshotFactStoreTest'`：2 用例通过。
- 本地差异覆盖率检查通过（修改的 4 处日志行均由上述测试执行）。

## 关闭条件

4 条告警待本变更进入 `main` 后的下一次 CodeQL 分析自动标记为 `fixed`；本轮不提前宣称关闭，也不手动 dismiss。
