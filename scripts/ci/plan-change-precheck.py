#!/usr/bin/env python3
# 用途：基于暂存区或 base/head 生成只读变更预检计划。
# 用法：python3 scripts/ci/plan-change-precheck.py --staged | --base origin/main --head HEAD [--json]。
"""输出命中路径、受影响模块、提交/推送/PR 门禁、生成物、建议命令和触发原因。"""

from __future__ import annotations

import argparse
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise SystemExit(f"cannot load {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


SCOPE = load_module("detect_change_scope", ROOT / "scripts/ci/detect-change-scope.py")
STRUCTURE = load_module("project_structure", ROOT / "scripts/ci/report-project-structure.py")

JAVA_SOURCE_SUFFIXES = (".java",)
MAPPER_MARKER = "/src/main/resources/mapper/"


def is_java(path: str) -> bool:
    return path.endswith(JAVA_SOURCE_SUFFIXES)


def is_mapper_resource(path: str) -> bool:
    return MAPPER_MARKER in path and path.endswith(".xml")


def is_app_config(path: str) -> bool:
    return (
        "/src/main/resources/application" in path
        or path.startswith("helm/")
        or path.startswith("deploy/docker/")
        or path.startswith("docker-compose")
        or path.startswith(".env")
    )


def gate(gate_id: str, reason: str, command: str | None = None) -> dict[str, str]:
    item = {"id": gate_id, "reason": reason}
    if command:
        item["command"] = command
    return item


def script_tests_for(path: str) -> list[str]:
    tests_dir = ROOT / "scripts/ci/tests"
    candidates: list[Path] = []
    if path.startswith("scripts/ci/tests/test_") and path.endswith(".py"):
        candidates.append(ROOT / path)
    elif path.startswith(("scripts/", "load-tests/scripts/")) or path.startswith(".githooks/"):
        name = Path(path).name
        stem = Path(name).stem.replace("-", "_")
        for candidate_name in (f"test_{stem}.py", f"test_{stem.removeprefix('check_')}.py"):
            candidate = tests_dir / candidate_name
            if candidate.is_file():
                candidates.append(candidate)
        for test in sorted(tests_dir.glob("test_*.py")):
            try:
                if name in test.read_text(encoding="utf-8", errors="ignore"):
                    candidates.append(test)
            except OSError:
                continue
    deduped: list[Path] = []
    for candidate in candidates:
        if candidate.is_file() and candidate not in deduped:
            deduped.append(candidate)
    return [str(candidate.relative_to(ROOT)) for candidate in deduped]


def executor_decisions(
    kind: str, files: list[str], scopes: list[str], comparison: tuple[str, str] | None = None
) -> list[dict[str, str]]:
    """由实际执行器的决策模式输出门禁 ID、执行意图与原因。"""
    with tempfile.TemporaryDirectory(prefix="change-plan-") as temporary:
        files_path = Path(temporary) / "files.txt"
        decisions_path = Path(temporary) / "decisions.tsv"
        files_path.write_text("\n".join(files) + ("\n" if files else ""), encoding="utf-8")
        decisions_path.write_bytes(b"")
        env = dict(os.environ)
        env["BATCH_GATE_DECISIONS_FILE"] = str(decisions_path)
        if kind == "commit":
            script = ROOT / "scripts/local/pre-commit-checks.sh"
            env.update(
                PRE_COMMIT_DECISION_ONLY="1",
                PRE_COMMIT_PLAN_FILE=str(files_path),
                PRE_COMMIT_PLAN_SCOPES=" ".join(scopes),
                PRE_COMMIT_PLAN_BASE=comparison[0] if comparison else "",
                PRE_COMMIT_PLAN_HEAD=comparison[1] if comparison else "",
            )
        else:
            script = ROOT / "scripts/local/pre-push-sdk-checks.sh"
            env.update(
                PRE_PUSH_DECISION_ONLY="1",
                PRE_PUSH_PLAN_FILES=str(files_path),
                PRE_PUSH_PLAN_SCOPES=" ".join(scopes),
                PRE_PUSH_PLAN_STAGED="0" if comparison else "1",
                PRE_PUSH_HEAD=comparison[1] if comparison else "HEAD",
                PRE_PUSH_BASE=comparison[0] if comparison else "HEAD",
            )
        completed = subprocess.run(["bash", str(script)], cwd=ROOT, env=env, capture_output=True, text=True)
        if completed.returncode != 0:
            raise SystemExit(
                f"{script.name} 决策模式退出 {completed.returncode}: "
                + (completed.stderr.strip() or completed.stdout.strip() or "无诊断输出")
            )
        decisions: list[dict[str, str]] = []
        seen: dict[str, dict[str, str]] = {}
        for line in decisions_path.read_text(encoding="utf-8").splitlines():
            code, _, rest = line.partition("\t")
            decision, _, reason = rest.partition("\t")
            if not code:
                continue
            if code in seen:
                if decision == "planned":
                    seen[code]["decision"] = "planned"
                continue
            item = {"id": code, "reason": reason, "decision": decision}
            seen[code] = item
            decisions.append(item)
        return decisions


def pr_jobs(files: list[str], result: dict[str, object], modules: list[str]) -> list[dict[str, str]]:
    scopes = set(result["scopes"])
    jobs = [gate("static-checks", "PR 必需聚合 context"), gate("pr-gate-scope", "统一变更分类")]
    if result.get("unit-required"):
        jobs.append(gate("unit-it-shards", "按影响模块选择单元/集成分片"))
    java_governance = bool(
        scopes
        & {"java", "maven", "sql", "database", "api", "tests", "config", "unknown", "governance"}
    )
    if java_governance:
        jobs.append(gate("PR tests / Java architecture and conventions", "Java/治理/数据/契约输入"))
    if "java" in scopes or "maven" in scopes:
        jobs.append(gate("PR checks / Java code quality", "Java 或构建输入变化"))
    if "sdk" in scopes:
        jobs.append(gate("SDK tests / consolidated report", "SDK 契约与传输"))
    if "docs" in scopes and not (scopes - {"docs"}):
        jobs.append(gate("PR checks / policy and configuration", "文档治理门禁"))
    else:
        jobs.append(gate("PR checks / policy and configuration", "策略、脚本、配置与契约门禁"))
    if "api" in scopes:
        jobs.append(gate("pr-gate contract jobs", "OpenAPI/前端契约同步"))
    if modules:
        jobs.append(gate("unit-affect-modules", "受影响模块: " + ", ".join(sorted(set(modules)))))
    return jobs


def generated_artifacts(files: list[str]) -> list[dict[str, str]]:
    artifacts: list[dict[str, str]] = []
    source_changed = any(
        not path.startswith(("docs/", "db/migration/")) and path.endswith((".java", ".sh", ".py", ".xml", ".yml", ".yaml"))
        for path in files
    )
    if source_changed:
        artifacts.append(
            gate("docs/stats/loc-current-lean.md", "tracked 源码变化后重新生成 LOC 快照", "python3 scripts/dev/lean-loc-report.py --write docs/stats/loc-current-lean.md")
        )
    if any(path.endswith(".java") for path in files):
        artifacts.append(
            gate("docs/stats/java-readability-inventory.md", "Java 变化后重新生成可读性清单", "python3 scripts/ci/report-java-readability-inventory.py --output docs/stats/java-readability-inventory.md")
        )
    if any(path.startswith("db/migration/") for path in files):
        artifacts.append(
            gate("batch-orchestrator/src/test/resources/db/platform-test-seed-manifest.sha256", "迁移变化后刷新 fresh schema 摘要", "bash scripts/local/refresh-fresh-schema-manifest.sh")
        )
    if any("src/main/java/" in path and path.endswith(".java") for path in files):
        artifacts.append(
            gate("docs/runbook/config-governance-registry.yml", "`@ConfigurationProperties` 可能变化", "python3 scripts/ci/check-config-governance.py --write")
        )
        artifacts.append(
            gate("batch-console-api/src/main/resources/config-governance-registry.json", "配置治理运行时目录", "python3 scripts/ci/check-config-governance.py --write")
        )
    if any(path.startswith("docs/api/") and path.endswith(("openapi.yaml", "openapi.yml")) for path in files):
        artifacts.append(
            gate("../batch-console/src/types/api.generated.ts", "后端 OpenAPI 变化需同步配对前端生成类型", "cd ../batch-console && npm run gen:api")
        )
    if any(path == "pom.xml" or path.endswith("/pom.xml") for path in files):
        artifacts.append(gate("docs/compliance/sbom.json", "POM/依赖变化后重建 SBOM", "bash scripts/local/pre-commit-checks.sh"))
    return artifacts


def plan(files: list[str], comparison: tuple[str, str] | None = None) -> dict[str, object]:
    report = STRUCTURE.build_report()
    mapping = report["path_mapping"]
    modules = sorted(
        {
            mapping[path]["module"]
            for path in files
            if path in mapping and mapping[path]["module"]
        }
    )
    result = SCOPE.classify_paths(files)
    scopes = list(result["scopes"])
    return {
        "changed_files": files,
        "scopes": scopes,
        "affected_modules": modules,
        "commit_gates": executor_decisions("commit", files, scopes, comparison),
        "push_gates": executor_decisions("push", files, scopes, comparison),
        "pr_jobs": pr_jobs(files, result, modules),
        "generated_artifacts": generated_artifacts(files),
        "suggested_commands": [
            "bash scripts/local/pre-commit-checks.sh",
            "PRE_COMMIT_DRY_RUN=1 bash scripts/local/pre-commit-checks.sh",
            "git push",
        ],
        "policy": "提交/推送门禁由实际执行器的决策模式输出；PR job 由工作流范围路由；未知路径沿用保守路由",
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--staged", action="store_true", help="Plan the staged index")
    parser.add_argument("--base", default="origin/main")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()

    try:
        files = SCOPE.staged_paths() if args.staged else SCOPE.changed_paths(args.base, args.head)
    except Exception as exc:  # noqa: BLE001 - CLI reports git failures verbatim
        print(f"unable to compute change plan: {exc}", file=sys.stderr)
        return 2
    result = plan(files, None if args.staged else (args.base, args.head))
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True))
        return 0
    print(f"changed files: {len(files)}")
    print(f"scopes: {', '.join(result['scopes'])}")
    print(f"affected modules: {', '.join(result['affected_modules']) or '-'}")
    for section in ("commit_gates", "push_gates", "pr_jobs", "generated_artifacts"):
        print(f"\n{section}:")
        for item in result[section]:
            decision = item.get("decision")
            suffix = f" [{decision}]" if decision else ""
            print(f"  - {item['id']}{suffix}: {item['reason']}")
    print("\nsuggested commands:")
    for command in result["suggested_commands"]:
        print(f"  {command}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
