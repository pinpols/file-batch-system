#!/usr/bin/env python3
# 用途：核对测试分片的关键测试是否都有本次实际执行报告。
# 用法：python3 scripts/ci/check-shard-test-execution.py --reports-root <目录> --shard <名称>=<制品>=<模块列表>。
# 扫描域：PR/Full 测试分片的 Surefire 报告与关键测试清单
# 独立规则：关键测试必须由本次分片实际执行；缺报告、全跳过、零用例、错模块、失败或旧报告均失败
"""对比分片关键测试清单与 Surefire 报告。

默认只核对清单内的关键测试，避免把环境门控用例当成缺口；`--all-classes`
可对分片模块的全部 `*Test` 逐类核对，并用豁免清单登记环境门控或无报告来源的类。
缺报告、全跳过、零用例、错模块、失败或错误、以及可选旧报告都判失败。
"""

from __future__ import annotations

import argparse
import fnmatch
import json
import re
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GATE_CODE = "SHARD_TEST_EXECUTION"
GATE_NAME = "分片测试执行对账"
DEFAULT_CRITICAL = ROOT / "scripts/ci/shard-critical-tests.json"
DEFAULT_EXEMPTIONS = ROOT / "scripts/ci/shard-test-exemptions.json"
DEFAULT_EXCLUDES = ("*IntegrationTest", "*ArchTest", "*ConventionTest")


def log(message: str) -> None:
    print(message, file=sys.stderr)


def source_test_classes(module: str, excludes: tuple[str, ...]) -> list[str]:
    test_root = ROOT / module / "src/test/java"
    if not test_root.is_dir():
        return []
    classes: list[str] = []
    for path in sorted(test_root.rglob("*.java")):
        name = path.stem
        if not name.endswith("Test") or name.startswith("Abstract"):
            continue
        if any(fnmatch.fnmatchcase(name, pattern) for pattern in excludes):
            continue
        source = path.read_text(encoding="utf-8", errors="ignore")
        package = re.search(r"\bpackage\s+([A-Za-z0-9_.]+)\s*;", source)
        classes.append(f"{package.group(1)}.{name}" if package else name)
    return classes


def report_paths(artifact_dir: Path, module: str, class_name: str) -> list[Path]:
    directory = artifact_dir / module / "target/surefire-reports"
    return sorted(directory.glob(f"TEST-{class_name}.xml"))


def misplaced_reports(root: Path, artifact: str, class_name: str) -> list[Path]:
    return [
        candidate
        for candidate in root.glob(f"**/TEST-{class_name}.xml")
        if candidate.relative_to(root).parts[0] != artifact
    ]


def validate_class(
    root: Path,
    artifact: str,
    module: str,
    class_name: str,
    max_age_seconds: int | None,
    problems: list[str],
    label: str,
) -> int:
    reports = report_paths(root / artifact, module, class_name)
    if not reports:
        misplaced = misplaced_reports(root, artifact, class_name)
        if misplaced:
            problems.append(
                f"{artifact}/{module}: {label} {class_name} 的报告出现在其他分片: "
                + ", ".join(path.relative_to(root).as_posix() for path in misplaced)
            )
        else:
            problems.append(f"{artifact}/{module}: 缺少{label} {class_name} 的 Surefire 报告")
        return 0
    if len(reports) > 1:
        problems.append(
            f"{artifact}/{module}: {label} {class_name} 存在多份报告: "
            + ", ".join(path.name for path in reports)
        )
        return 0
    report = reports[0]
    if max_age_seconds is not None and time.time() - report.stat().st_mtime > max_age_seconds:
        problems.append(f"{artifact}/{module}: {report.name} 早于本次允许的执行时间窗")
    try:
        suite = ET.parse(report).getroot()
    except (ET.ParseError, OSError) as error:
        problems.append(f"{artifact}/{module}: 无法读取 {report.name}: {error}")
        return 0
    cases = suite.findall("testcase")
    tests = int(float(suite.attrib.get("tests", "0")))
    skipped = int(float(suite.attrib.get("skipped", "0")))
    failures = int(float(suite.attrib.get("failures", "0")))
    errors = int(float(suite.attrib.get("errors", "0")))
    if tests == 0 or not cases:
        problems.append(f"{artifact}/{module}: {label} {class_name} 没有执行任何用例")
    elif skipped >= tests:
        problems.append(f"{artifact}/{module}: {label} {class_name} 的用例全部被跳过")
    if failures or errors:
        problems.append(f"{artifact}/{module}: {label} {class_name} 报告存在失败或错误")
    return tests


def load_json(path: Path, expected: type) -> object:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise SystemExit(f"无法读取 {path}: {error}")


def validate_manifest(entries: object, source: str) -> list[dict[str, str]]:
    if not isinstance(entries, list):
        raise SystemExit(f"{source} 应为数组")
    normalized: list[dict[str, str]] = []
    for entry in entries:
        if not isinstance(entry, dict) or not entry.get("class") or not entry.get("reason"):
            raise SystemExit(f"{source} 每项需要 class 和 reason: {entry}")
        normalized.append({"class": entry["class"], "reason": entry["reason"]})
    return normalized


def module_for_class(modules: list[str], class_name: str) -> str | None:
    simple_name = class_name.rsplit(".", 1)[-1] + ".java"
    for module in modules:
        if any((ROOT / module / "src/test/java").rglob(simple_name)):
            return module
    return None


def parse_shard(spec: str) -> tuple[str, str, list[str]]:
    name, separator, rest = spec.partition("=")
    artifact, separator_two, modules = rest.partition("=")
    if not separator or not separator_two or not name or not artifact or not modules:
        raise argparse.ArgumentTypeError(f"分片格式应为 名称=制品=模块1,模块2: {spec}")
    return name, artifact, [module.strip() for module in modules.split(",") if module.strip()]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reports-root", type=Path, required=True)
    parser.add_argument("--shard", action="append", type=parse_shard, required=True)
    parser.add_argument("--critical-tests", type=Path, default=DEFAULT_CRITICAL)
    parser.add_argument("--exemptions", type=Path, default=DEFAULT_EXEMPTIONS)
    parser.add_argument("--all-classes", action="store_true")
    parser.add_argument(
        "--exclude",
        action="append",
        default=None,
        help="--all-classes 的类名排除 glob（默认 *IntegrationTest、*ArchTest、*ConventionTest）",
    )
    parser.add_argument("--max-age-seconds", type=int, default=None)
    args = parser.parse_args()

    excludes = tuple(args.exclude) if args.exclude else DEFAULT_EXCLUDES
    critical_raw = load_json(args.critical_tests, dict)
    exemption_raw = load_json(args.exemptions, dict) if args.exemptions.is_file() else {}
    problems: list[str] = []
    total_expected = total_tests = total_exempted = 0
    summary: list[str] = []
    for name, artifact, modules in args.shard:
        if not (args.reports_root / artifact).is_dir():
            problems.append(f"{name}: 缺少分片制品目录 {artifact}")
            continue
        if args.all_classes:
            critical = [{"class": cls, "reason": "全部测试类"} for module in modules for cls in source_test_classes(module, excludes)]
        else:
            critical = validate_manifest(critical_raw.get(name, []), f"{args.critical_tests}:{name}")
            if not critical:
                problems.append(f"{name}: 缺少关键测试清单或清单为空")
                continue
        exemptions = {
            item["class"]: item["reason"]
            for item in validate_manifest(exemption_raw.get(name, []), f"{args.exemptions}:{name}")
        }
        executed = 0
        for entry in critical:
            class_name = entry["class"]
            if class_name in exemptions:
                total_exempted += 1
                continue
            module = module_for_class(modules, class_name)
            if module is None:
                problems.append(f"{name}: 清单类 {class_name} 不在分片模块 {modules}")
                continue
            executed += validate_class(
                args.reports_root, artifact, module, class_name, args.max_age_seconds, problems, "关键测试"
            )
        total_expected += len([entry for entry in critical if entry["class"] not in exemptions])
        total_tests += executed
        summary.append(f"{name}: 应核对 {len(critical) - len([e for e in critical if e['class'] in exemptions])} 类，实际执行用例 {executed}")

    for line in summary:
        print(line)
    if problems:
        print(f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME} | 发现问题 {len(problems)} 项", file=sys.stderr)
        for problem in problems:
            print(f"  - {problem}", file=sys.stderr)
        return 1
    print(
        f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME} | "
        f"应核对类 {total_expected}，执行用例 {total_tests}，豁免 {total_exempted}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
