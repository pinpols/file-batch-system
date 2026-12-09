#!/usr/bin/env python3
# 用途：从仓库事实生成只读项目结构与模块归属报告。
# 用法：python3 scripts/ci/report-project-structure.py [--json] [--check] [--path <repo-path>]。
"""递归读取 Maven reactor、Git 跟踪文件和既有资产索引，输出稳定结构报告。

不修改仓库，不依赖 target/ 等构建产物；模块职责和依赖例外仍以人工维护文档为准。
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

EXCLUDED_DIRS = {
    ".git",
    ".idea",
    ".ruff_cache",
    ".venv",
    ".vscode",
    "__pycache__",
    "build",
    "dist",
    "logs",
    "node_modules",
    "reports",
    "target",
}

# 仓库根下不进入 Maven reactor、但有明确工程职责的目录。
AREA_RULES = {
    ".agents": "agent-skills",
    ".github": "ci",
    ".githooks": "git-hooks",
    "config": "quality-config",
    "db": "database",
    "deploy": "deployment",
    "docs": "documentation",
    "examples": "examples",
    "helm": "deployment",
    "load-tests": "load-tests",
    "scripts": "engineering-scripts",
    "security-scan": "security-scan",
    "test-data": "test-data",
    "tests": "tests",
    ".mvn": "build-tooling",
    "secrets": "secrets",
    "sdk": "sdk",
    "sdk/go": "sdk-go",
    "sdk/python": "sdk-python",
    "sdk/rust": "sdk-rust",
    "sdk/typescript": "sdk-typescript",
}

INDEPENDENT_REACTORS = {
    "load-tests": "pom.xml",
    "security-scan": "pom.xml",
}



def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def child_text(element: ET.Element, name: str) -> str | None:
    for child in element:
        if local_name(child.tag) == name and child.text and child.text.strip():
            return child.text.strip()
    return None


def parse_pom(pom_path: Path) -> dict[str, object]:
    root = ET.parse(pom_path).getroot()
    modules = []
    for child in root:
        if local_name(child.tag) != "modules":
            continue
        for module in child:
            if local_name(module.tag) == "module" and module.text and module.text.strip():
                modules.append(module.text.strip())
    packaging = child_text(root, "packaging") or "jar"
    artifact = child_text(root, "artifactId") or pom_path.parent.name
    parent = None
    for child in root:
        if local_name(child.tag) == "parent":
            parent = child_text(child, "artifactId")
    return {
        "artifact_id": artifact,
        "packaging": packaging,
        "parent_artifact": parent,
        "modules": modules,
    }


def discover_reactor(root: Path = ROOT) -> list[dict[str, object]]:
    modules: list[dict[str, object]] = []
    queue: list[tuple[Path, str | None, str]] = [(root, None, "pom.xml")]
    visited: set[Path] = set()
    while queue:
        directory, parent_artifact, declared_by = queue.pop(0)
        pom = directory / "pom.xml"
        if not pom.is_file():
            missing_relative = directory.relative_to(root).as_posix() if directory != root else "."
            modules.append(
                {
                    "path": missing_relative,
                    "artifact_id": None,
                    "packaging": None,
                    "kind": "missing",
                    "parent": parent_artifact,
                    "build_entry": f"{missing_relative}/pom.xml",
                    "declared_by": declared_by,
                }
            )
            continue
        absolute = directory.resolve()
        if absolute in visited:
            continue
        visited.add(absolute)
        metadata = parse_pom(pom)
        relative = "." if directory == root else directory.relative_to(root).as_posix()
        kind = "aggregator" if metadata["packaging"] == "pom" else "module"
        modules.append(
            {
                "path": relative,
                "artifact_id": metadata["artifact_id"],
                "packaging": metadata["packaging"],
                "kind": kind,
                "parent": parent_artifact,
                "build_entry": "pom.xml" if relative == "." else f"{relative}/pom.xml",
            }
        )
        for child in metadata["modules"]:
            queue.append(
                (
                    directory / str(child),
                    str(metadata["artifact_id"]),
                    f"{relative}/pom.xml" if relative != "." else "pom.xml",
                )
            )
    return modules


def tracked_files() -> list[str]:
    output = subprocess.check_output(["git", "-C", str(ROOT), "ls-files", "-z"])
    return [item.decode("utf-8") for item in output.split(b"\0") if item]


def is_excluded(path: str) -> bool:
    return any(component in EXCLUDED_DIRS for component in Path(path).parts)


def area_for(path: str) -> str | None:
    parts = Path(path).parts
    if len(parts) == 1:
        # 仓库根文件归 repository-root；新增顶层目录仍须显式登记 area。
        return "repository-root"
    for depth in range(len(parts) - 1, 0, -1):
        prefix = Path(*parts[:depth]).as_posix()
        if prefix in AREA_RULES:
            return AREA_RULES[prefix]
    return None


def module_for(path: str, modules: list[dict[str, object]]) -> str | None:
    best: str | None = None
    for module in modules:
        module_path = str(module["path"])
        if module_path == ".":
            continue
        if path == module_path or path.startswith(module_path + "/"):
            if best is None or len(module_path) > len(best):
                best = module_path
    return best


def build_report() -> dict[str, object]:
    modules = discover_reactor(ROOT)
    files = tracked_files()
    module_paths = {str(module["path"]) for module in modules if module["path"] != "."}
    for area, entry in INDEPENDENT_REACTORS.items():
        pom = ROOT / area / entry
        if pom.is_file() and area not in module_paths:
            metadata = parse_pom(pom)
            modules.append(
                {
                    "path": area,
                    "artifact_id": metadata["artifact_id"],
                    "packaging": metadata["packaging"],
                    "kind": "independent-reactor",
                    "parent": metadata["parent_artifact"],
                    "build_entry": f"{area}/{entry}",
                }
            )
            module_paths.add(area)

    excluded = [path for path in files if is_excluded(path)]
    mapping: dict[str, dict[str, str | None]] = {}
    unknown: list[str] = []
    for path in files:
        if is_excluded(path):
            continue
        module = module_for(path, modules)
        area = area_for(path)
        if module is None and area is None:
            unknown.append(path)
        mapping[path] = {"module": module, "area": area}
    return {
        "repository_root": str(ROOT),
        "modules": sorted(modules, key=lambda item: str(item["path"])),
        "areas": sorted(set(AREA_RULES.values())),
        "tracked_files": len(files),
        "excluded_tracked_files": sorted(excluded),
        "unmapped_tracked_files": sorted(unknown),
        "path_mapping": mapping,
    }


def check_report(report: dict[str, object]) -> list[str]:
    errors: list[str] = []
    for module in report["modules"]:
        if module.get("kind") == "missing":
            errors.append(
                f"module declared in {module.get('declared_by')} is missing: {module['path']}"
            )
            continue
        entry = ROOT / str(module["build_entry"])
        if not entry.is_file():
            errors.append(f"module build entry missing: {module['build_entry']}")
    if report["excluded_tracked_files"]:
        errors.extend(f"tracked build/runtime artifact: {path}" for path in report["excluded_tracked_files"])
    if report["unmapped_tracked_files"]:
        errors.extend(f"tracked path has no module/area owner: {path}" for path in report["unmapped_tracked_files"])
    return errors


def query_path(report: dict[str, object], path: str) -> dict[str, object]:
    normalized = path.removeprefix("./")
    mapping = report["path_mapping"].get(normalized)
    if mapping is None:
        return {"path": normalized, "module": None, "area": None, "known": False}
    module = mapping["module"]
    module_details = next(
        (item for item in report["modules"] if item["path"] == module),
        None,
    )
    return {
        "path": normalized,
        "module": module,
        "module_artifact": module_details["artifact_id"] if module_details else None,
        "build_entry": module_details["build_entry"] if module_details else None,
        "area": mapping["area"],
        "known": True,
    }


def print_human(report: dict[str, object]) -> None:
    print("Project structure (read-only)")
    print(f"  tracked files: {report['tracked_files']}")
    print(f"  modules: {len(report['modules'])}")
    for module in report["modules"]:
        print(f"    {module['path']:32} {module['kind']:18} {module['artifact_id']}")
    print(f"  areas: {', '.join(report['areas'])}")
    if report["unmapped_tracked_files"]:
        print("  unmapped:")
        for path in report["unmapped_tracked_files"]:
            print(f"    {path}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json", action="store_true", help="Print machine-readable report")
    parser.add_argument("--check", action="store_true", help="Fail on unmapped paths or missing build entries")
    parser.add_argument("--path", help="Explain the owner and build entry for one repository path")
    args = parser.parse_args()

    report = build_report()
    if args.path:
        print(json.dumps(query_path(report, args.path), ensure_ascii=False, indent=2))
        return 0

    if args.check:
        errors = check_report(report)
        for error in errors:
            print(f"ERROR: {error}", file=sys.stderr)
        print(
            f"{'✅ 通过' if not errors else '❌ 不通过'} | code=PROJECT_STRUCTURE | "
            f"modules={len(report['modules'])} files={report['tracked_files']} errors={len(errors)}"
        )
        return 1 if errors else 0

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print_human(report)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
