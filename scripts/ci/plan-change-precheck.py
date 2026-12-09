#!/usr/bin/env python3
# 用途：基于暂存区或 base/head 生成只读变更预检计划。
# 用法：python3 scripts/ci/plan-change-precheck.py --staged | --base origin/main --head HEAD [--json]。
"""输出命中路径、受影响模块、提交/推送/PR 门禁、生成物、建议命令和触发原因。"""

from __future__ import annotations

import argparse
import importlib.util
import json
import sys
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


def commit_gates(files: list[str]) -> list[dict[str, str]]:
    gates = [
        gate("PRE_COMMIT_COMMENT_LANGUAGE", "所有暂存变更的注释语言增量检查"),
        gate("PRE_COMMIT_DIFF_CHECK", "所有暂存变更的空白与冲突标记检查"),
        gate("PRE_COMMIT_UTF8_ENCODING", "所有暂存变更的 UTF-8 编码检查"),
        gate("PRE_COMMIT_REPOSITORY_HYGIENE", "仓库卫生与生成物检查"),
    ]
    if any(is_java(path) for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_SPOTLESS", "暂存 Java 需要格式化并只回写目标文件"),
                gate("PRE_COMMIT_JAVA_LOGGING", "暂存 Java 的日志与异常输出约定"),
                gate("PRE_COMMIT_JAVA_CONTRACT", "暂存 Java 的固定契约与协议值"),
                gate("PRE_COMMIT_JAVA_READABILITY", "暂存 Java 的可读性约定"),
                gate("PRE_COMMIT_JAVA_LOMBOK_INJECTION", "暂存 Java 的 Lombok/依赖注入规约"),
                gate("PRE_COMMIT_JAVA_TEXT_BLOCK_STYLE", "暂存 Java 的文本块格式"),
                gate("PRE_COMMIT_JAVA_STRUCTURED_STRING_CONCAT", "暂存 Java 的结构化多行字符串"),
                gate("PRE_COMMIT_JAVA_SUPPRESSION_REGISTRY", "暂存 Java 的静态检查抑制项"),
                gate("PRE_COMMIT_MAPOF_NULL_VALUES", "暂存 Java 的 Map/List/Set.of 空值风险"),
                gate("PRE_COMMIT_PIPELINE_SUMMARY_KEYS", "摘要键跨文件契约"),
                gate("PRE_COMMIT_TEST_CONVENTIONS", "测试代码约定"),
            ]
        )
    if any(is_mapper_resource(path) for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_MYBATIS_GENERATED_KEYS", "Mapper XML 可能影响 generated key"),
                gate("PRE_COMMIT_NO_POSITIONAL_INSERT_SELECT_STAR", "Mapper XML 位置式 SQL 检查"),
                gate("PRE_COMMIT_MAPPER_STATUS_WRITE", "暂存索引快照中的 Mapper 状态写入约定"),
            ]
        )
    if any(path.endswith((".sh", ".bash", ".zsh")) for path in files) or any(
        path.startswith(".githooks/") for path in files
    ):
        gates.extend(
            [
                gate("PRE_COMMIT_SHELLCHECK", "Shell 语法与 ShellCheck"),
                gate("PRE_COMMIT_SHELL_PORTABILITY", "Shell 可移植性"),
            ]
        )
    if any(path.startswith(("scripts/", "load-tests/scripts/", ".githooks/")) for path in files):
        gates.append(gate("PRE_COMMIT_SCRIPT_GOVERNANCE", "脚本治理"))
        mapped = sorted({test for path in files for test in script_tests_for(path)})
        if mapped:
            gates.append(
                gate(
                    "PRE_COMMIT_SELECTED_SCRIPT_TESTS",
                    "变更脚本/测试/共享 helper 的已存在自测",
                    "python3 -m unittest " + " ".join(mapped),
                )
            )
    if any(path.startswith("docs/") or path.endswith(".md") for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_DOCS_STRUCTURE", "文档结构与索引"),
                gate("PRE_COMMIT_DOC_TIMESTAMP_POLICY", "文档日期命名策略"),
                gate("PRE_COMMIT_CODE_DOC_REFERENCES", "代码与文档路径引用"),
                gate("PRE_COMMIT_SLO_SLI_CATALOG", "SLO/SLI 目录治理"),
            ]
        )
    if any(path.startswith((".github/workflows/", ".github/actions/")) for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_ACTIONLINT", "GitHub Actions 语法"),
                gate("PRE_COMMIT_ACTION_PINNING", "Actions SHA 固定"),
                gate("PRE_COMMIT_SOFT_GATES", "门禁报告/忽略模式"),
                gate("PRE_COMMIT_FLAKY_QUARANTINE", "flaky 测试隔离"),
                gate("PRE_COMMIT_JAVA_GOVERNANCE_INVENTORY", "Java 治理测试清单"),
            ]
        )
    if any(is_app_config(path) for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_CONFIG_DEFAULTS_SYNC", "应用配置/Helm/Compose 默认值同步"),
                gate("PRE_COMMIT_FEATURE_SWITCH_REGISTRY", "功能开关注册表"),
                gate("PRE_COMMIT_ENV_VARIABLE_GOVERNANCE", "环境变量治理"),
            ]
        )
    if any("/src/main/java/" in path and path.endswith(".java") for path in files):
        gates.append(gate("PRE_COMMIT_CONFIG_GOVERNANCE_SYNC", "配置治理登记表可能需同步"))
    if any(path.startswith("db/migration/") for path in files):
        gates.extend(
            [
                gate("PRE_COMMIT_FLYWAY_SCHEMA", "Flyway 文件与版本顺序"),
                gate("PRE_COMMIT_MIGRATION_SAFETY", "迁移安全 lint"),
                gate("PRE_COMMIT_SCHEMA_GOVERNANCE_ASSETS", "fresh schema 清单同步"),
            ]
        )
    if any(path == "pom.xml" or path.endswith("/pom.xml") for path in files):
        gates.append(gate("PRE_COMMIT_DEPENDENCY_BOUNDARIES", "模块依赖边界"))
    return gates


def push_gates(files: list[str]) -> list[dict[str, str]]:
    gates = [
        gate("PRE_PUSH_SCOPE", "按待推提交与基线计算差异"),
        gate("PRE_PUSH_INFRA_SNAPSHOT", "隔离 worktree 中执行静态检查"),
    ]
    if any(is_java(path) for path in files) or any(
        path == "pom.xml" or path.endswith("/pom.xml") for path in files
    ):
        gates.append(gate("PRE_PUSH_JAVA_GOVERNANCE", "Java/构建输入变化执行治理测试"))
    if any(is_mapper_resource(path) for path in files):
        gates.append(gate("PRE_PUSH_JAVA_GOVERNANCE", "Mapper-only 变化执行治理测试"))
    if any(path.endswith(".sh") for path in files):
        gates.append(gate("PRE_PUSH_SHELL_SCRIPTS", "Shell 语法与 ShellCheck"))
    if any(path.startswith("db/migration/") for path in files):
        gates.append(
            gate(
                "PRE_PUSH_FLYWAY_MIGRATION",
                "迁移版本顺序、重复版本与 archive 镜像配对（pre-push 内联检查）",
            )
        )
    return gates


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


def plan(files: list[str]) -> dict[str, object]:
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
    return {
        "changed_files": files,
        "scopes": result["scopes"],
        "affected_modules": modules,
        "commit_gates": commit_gates(files),
        "push_gates": push_gates(files),
        "pr_jobs": pr_jobs(files, result, modules),
        "generated_artifacts": generated_artifacts(files),
        "suggested_commands": [
            "bash scripts/local/pre-commit-checks.sh",
            "PRE_COMMIT_DRY_RUN=1 bash scripts/local/pre-commit-checks.sh",
            "git push",
        ],
        "policy": "未知路径沿用保守路由；本计划为只读预览，实际门禁以钩子和 PR job 为准",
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
    result = plan(files)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True))
        return 0
    print(f"changed files: {len(files)}")
    print(f"scopes: {', '.join(result['scopes'])}")
    print(f"affected modules: {', '.join(result['affected_modules']) or '-'}")
    for section in ("commit_gates", "push_gates", "pr_jobs", "generated_artifacts"):
        print(f"\n{section}:")
        for item in result[section]:
            print(f"  - {item['id']}: {item['reason']}")
    print("\nsuggested commands:")
    for command in result["suggested_commands"]:
        print(f"  {command}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
