#!/usr/bin/env python3
# 用途：检查 Redis key、MDC、HTTP header 与 Map 投影键的字面量边界。
# 用法：在仓库根目录执行 python3 scripts/ci/check-key-literals.py [--root <repo>]。
# 扫描域：java,keys
# 独立规则：Redis/MDC/Header/Map 字面量边界无法并入字段命名检查。
"""生产 Java 代码中的 Key 字面量必须收敛到唯一所有者。

- Redis：只允许在 BatchRedisKeys 定义 `"batch:..."`。
- MDC：只允许通过 BatchMdc/StructuredLogField，不直接 `MDC.put/get("...")`。
- Header：租户/幂等/请求追踪 header 只允许在 CommonConstants 定义。
- Map：snake_case 投影键只允许在已登记的数据库行/证据/外部协议投影类。
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

REDIS_ALLOW = {
    "batch-common/src/main/java/io/github/pinpols/batch/common/redis/BatchRedisKeys.java",
}
HEADER_ALLOW = {
    "batch-common/src/main/java/io/github/pinpols/batch/common/constants/CommonConstants.java",
}
MDC_ALLOW: set[str] = set()
MAP_ALLOW = {
    "batch-common/src/main/java/io/github/pinpols/batch/common/utils/AlertLabels.java",
    "batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantConfigPackageRowProjections.java",
    "batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/view/FileChannelConfigQueryView.java",
    "batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/ops/view/ResourceQueueRow.java",
    "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/domain/view/FileGovernanceViews.java",
    "batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/infrastructure/FileTemplateMappingDraftBuilder.java",
    "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/forensic/ForensicExportService.java",
    "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/governance/AlertmanagerEmitPublisher.java",
}
REDIS = re.compile(r'"batch:[a-z][^"]*"')
MDC = re.compile(r"MDC\.(?:put|get|remove|putIfAbsent)\s*\(\s*\"([^\"]+)\"")
HEADER = re.compile(r'"(X-Tenant-Id|X-Batch-Tenant-Id|X-Idempotency-Key|Idempotency-Key)"')
MAP = re.compile(r"\.(?:put|putIfAbsent)\s*\(\s*\"([a-z][a-zA-Z0-9]*_[a-zA-Z0-9_]+)\"")


def java_files(root: Path):
    for module in sorted(root.glob("batch-*")):
        source_root = module / "src/main/java"
        if source_root.is_dir():
            yield from source_root.rglob("*.java")


def check_file(root: Path, path: Path) -> list[str]:
    relative = path.relative_to(root).as_posix()
    violations: list[str] = []
    for line_number, line in enumerate(
        path.read_text(encoding="utf-8", errors="replace").splitlines(), start=1
    ):
        if relative not in REDIS_ALLOW and REDIS.search(line):
            violations.append(f"{relative}:{line_number}: Redis literal must live in BatchRedisKeys")
        if relative not in MDC_ALLOW and MDC.search(line):
            violations.append(f"{relative}:{line_number}: use BatchMdc/StructuredLogField instead of MDC literal")
        if relative not in HEADER_ALLOW and HEADER.search(line):
            violations.append(f"{relative}:{line_number}: header name must live in CommonConstants")
        if relative not in MAP_ALLOW and MAP.search(line):
            violations.append(f"{relative}:{line_number}: snake_case Map key outside registered projection")
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=Path(__file__).resolve().parents[2], type=Path)
    args = parser.parse_args(argv)
    root = args.root.resolve()
    if not any(root.glob("batch-*")):
        print(f"[key-literals] no batch-* modules under {root}", file=sys.stderr)
        return 2
    violations: list[str] = []
    for path in java_files(root):
        violations.extend(check_file(root, path))
    if violations:
        for violation in violations:
            print(f"[key-literals] {violation}", file=sys.stderr)
        print(f"[key-literals] {len(violations)} violation(s)", file=sys.stderr)
        return 1
    print("[key-literals] OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
