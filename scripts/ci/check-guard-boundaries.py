#!/usr/bin/env python3
# 用途：核对 Controller、Worker、Mapper、SDK 四个边界的现行守卫仍被登记并接入治理执行。
# 用法：在仓库根目录执行 python3 scripts/ci/check-guard-boundaries.py。
# 扫描域：Controller、Worker、Mapper、SDK 四个边界的治理守卫与执行入口
# 独立规则：每个边界至少登记一条 *ArchTest/*ConventionTest 或依赖边界脚本，且仍在治理执行范围
"""防退化检查：四类边界至少各有一条治理守卫，且守卫在治理测试入口的实际范围内。"""

from __future__ import annotations

import argparse
import importlib.util
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "scripts/ci/java-guard-boundaries.json"
REQUIRED_BOUNDARIES = {"controller", "worker", "mapper", "sdk"}
GATE_CODE = "JAVA_GUARD_BOUNDARIES"
GATE_NAME = "四个边界的治理守卫"


def discover_governance_tests(root: Path) -> set[str]:
    # 与本地和 CI 的 Maven 执行入口共享源码发现逻辑。
    path = root / "scripts/ci/check-java-governance-test-coverage.py"
    spec = importlib.util.spec_from_file_location("java_governance_inventory", path)
    if spec is None or spec.loader is None:
        raise ValueError(f"无法加载治理测试清单: {path}")
    inventory = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = inventory
    spec.loader.exec_module(inventory)
    return {test.qualified_name for test in inventory.discover(root)}


def check_manifest(manifest_path: Path = MANIFEST) -> list[str]:
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        return [f"无法读取 {manifest_path}: {error}"]
    problems: list[str] = []
    boundaries = manifest.get("boundaries") if isinstance(manifest, dict) else None
    if not isinstance(boundaries, list) or not boundaries:
        return ["清单缺少 boundaries 数组"]
    try:
        inventory = discover_governance_tests(ROOT)
        runner = (ROOT / "scripts/ci/run-java-governance-tests.sh").read_text(encoding="utf-8")
    except (OSError, ValueError) as error:
        return [f"无法读取 Java 治理执行入口或源码清单: {error}"]
    if not all(marker in runner for marker in (
        "check-java-governance-test-coverage.py --print-modules",
        "*ArchTest,*ConventionTest",
    )):
        problems.append("Java 治理入口未使用治理测试模块和类选择器")
    seen: set[str] = set()
    for boundary in boundaries:
        if not isinstance(boundary, dict):
            problems.append("边界条目应为对象")
            continue
        name = boundary.get("name")
        if not isinstance(name, str) or name not in REQUIRED_BOUNDARIES or name in seen:
            problems.append(f"未知或重复的边界: {name}")
            continue
        seen.add(name)
        tests = boundary.get("tests", [])
        scripts = boundary.get("scripts", [])
        if not boundary.get("description"):
            problems.append(f"边界登记缺少 name/description: {boundary}")
            continue
        if not all(
            isinstance(entries, list)
            and all(isinstance(entry, str) and entry.strip() for entry in entries)
            for entries in (tests, scripts)
        ):
            problems.append(f"{name}: tests 和 scripts 应为有效路径或类名的数组")
            continue
        if not tests and not scripts:
            problems.append(f"{name}: 未登记任何守卫")
        for qualified_name in tests:
            if qualified_name not in inventory:
                problems.append(f"{name}: 治理测试清单缺少 {qualified_name}")
        for script in scripts:
            if not (ROOT / script).is_file():
                problems.append(f"{name}: 缺少守卫脚本 {script}")
    for missing in sorted(REQUIRED_BOUNDARIES - seen):
        problems.append(f"缺少边界: {missing}")
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=MANIFEST)
    args = parser.parse_args()
    problems = check_manifest(args.manifest)
    if problems:
        print(f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME}", file=sys.stderr)
        for problem in problems:
            print(f"  - {problem}", file=sys.stderr)
        return 1
    count = len(json.loads(args.manifest.read_text(encoding="utf-8"))["boundaries"])
    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME} | boundaries={count}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
