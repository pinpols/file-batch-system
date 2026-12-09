#!/usr/bin/env python3
# 用途：从权威输入检查生成物与配对前端契约是否漂移。
# 用法：python3 scripts/ci/check-generated-contract-drift.py [--check] [--json] [--frontend-root ../batch-console]。
# 扫描域：生成物与配对前端契约（OpenAPI 生成类型、配置治理、LOC、可读性、schema 资产）
# 独立规则：只读对比权威输入与输出；前端仓库缺失记为 not_checked，不冒充通过
"""只读检查生成物同步状态；--check 在漂移或工具失败时返回非零。"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_FRONTEND = ROOT.parent / "batch-console"


def run(
    command: list[str], cwd: Path = ROOT, env_extra: dict[str, str] | None = None
) -> tuple[int, str]:
    env = None
    if env_extra:
        env = {**dict(__import__("os").environ), **env_extra}
    completed = subprocess.run(command, cwd=cwd, text=True, capture_output=True, env=env)
    output = (completed.stdout + completed.stderr).strip()
    return completed.returncode, output


def git_sha(path: Path) -> str | None:
    if not path.exists():
        return None
    code, output = run(["git", "-C", str(path), "rev-parse", "HEAD"])
    return output.splitlines()[0] if code == 0 else None


def check_row(identifier: str, source: str, target: str, command: list[str], cwd: Path = ROOT) -> dict[str, object]:
    code, output = run(command, cwd=cwd)
    status = "ok" if code == 0 else "drift"
    return {
        "id": identifier,
        "source": source,
        "target": target,
        "status": status,
        "exit_code": code,
        "detail": output.splitlines()[-8:] if output else [],
        "command": " ".join(command),
    }


def api_drift(frontend: Path) -> dict[str, object]:
    script = frontend / "scripts/check-api-drift.sh"
    backend_openapi = ROOT / "docs/api/console-api.openapi.yaml"
    row = {
        "id": "openapi-frontend-generated-types",
        "source": "docs/api/console-api.openapi.yaml",
        "target": "../batch-console/src/types/api.generated.ts",
        "backend_sha": git_sha(ROOT),
        "frontend_sha": git_sha(frontend),
    }
    if not frontend.is_dir() or not script.is_file():
        return {**row, "status": "not_checked", "detail": ["frontend repository or check-api-drift.sh not found"]}
    # 前端脚本默认读取同级 file-batch-system；显式传入当前 checkout 的 OpenAPI 以保证可复验。
    code, output = run(
        ["bash", "scripts/check-api-drift.sh", "--quiet"],
        cwd=frontend,
        env_extra={"BE_OPENAPI_PATH": str(backend_openapi), "BE_OPENAPI_URL": ""},
    )
    return {
        **row,
        "status": "ok" if code == 0 else ("drift" if code == 1 else "error"),
        "exit_code": code,
        "detail": output.splitlines()[-8:],
        "command": "cd ../batch-console && bash scripts/check-api-drift.sh --quiet",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--frontend-root", type=Path, default=DEFAULT_FRONTEND)
    parser.add_argument(
        "--require-frontend",
        action="store_true",
        help="Frontend input is required; not_checked becomes an error",
    )
    args = parser.parse_args()
    frontend = args.frontend_root.resolve()

    rows = [
        api_drift(frontend),
        check_row(
            "config-governance-registry",
            "src/main/java `@ConfigurationProperties` 与 config 输入",
            "docs/runbook/config-governance-registry.yml + batch-console-api config registry",
            [sys.executable, "scripts/ci/check-config-governance.py"],
        ),
        check_row(
            "lean-loc-snapshot",
            "tracked 源码",
            "docs/stats/loc-current-lean.md",
            [sys.executable, "scripts/ci/check-loc-snapshot.py"],
        ),
        check_row(
            "java-readability-inventory",
            "生产 Java 源码",
            "docs/stats/java-readability-inventory.md",
            [
                sys.executable,
                "scripts/ci/report-java-readability-inventory.py",
                "--check",
                "docs/stats/java-readability-inventory.md",
            ],
        ),
        check_row(
            "schema-governance-assets",
            "db/migration 与结构清单",
            "fresh schema / 结构治理资产",
            [sys.executable, "scripts/ci/check-schema-governance-assets.py"],
        ),
    ]
    # OpenAPI 字段级契约已由 PR gate 的 Java/OpenAPI 检查覆盖，这里只报告跨仓生成类型漂移。

    if args.require_frontend:
        for row in rows:
            if row["status"] == "not_checked":
                row["status"] = "error"
                row["detail"] = list(row.get("detail", [])) + [
                    "--require-frontend: 配对前端输入缺失，不能记为跳过"
                ]
    failing = [row for row in rows if row["status"] in {"drift", "error"}]
    if args.json:
        print(json.dumps({"rows": rows, "ok": not failing}, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        for row in rows:
            print(f"{row['status']:11} {row['id']}: {row['source']} -> {row['target']}")
            if row["status"] != "ok":
                for line in row.get("detail", []):
                    print(f"    {line}")
        print(f"{'✅ 通过' if not failing else '❌ 存在漂移/错误'} | generated-contract rows={len(rows)}")
    return 1 if args.check and failing else 0


if __name__ == "__main__":
    raise SystemExit(main())
