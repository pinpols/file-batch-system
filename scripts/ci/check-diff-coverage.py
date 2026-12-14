#!/usr/bin/env python3
# 用途：使用 JaCoCo XML 校验本次变更新增/修改的可执行 Java 行覆盖率。
# 用法：python3 scripts/ci/check-diff-coverage.py --base <基线引用> --path <JaCoCo XML 路径>。
"""使用 JaCoCo XML 校验本次变更新增/修改的可执行 Java 行覆盖率。

record、entity 包和 JPA 实体等数据载体不要求行为测试，按源文件整体豁免；
装配配置类、监听器和普通业务类仍按变更行计算。
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
HUNK = re.compile(r"@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")
TOP_LEVEL_TYPE = re.compile(
    r"(?m)^(?:public\s+|protected\s+|private\s+|static\s+|final\s+|sealed\s+|non-sealed\s+|strictfp\s+|abstract\s+)*"
    r"(?:class|interface|enum|record|@interface)\s+[\w$]+"
)
ENTITY_ANNOTATION = re.compile(r"(?m)^[ \t]*@(?:[\w.]+\.)?(?:Entity|Embeddable|MappedSuperclass)\b")


def changed_lines(base: str, paths: list[str], root: Path = ROOT) -> dict[Path, set[int]]:
    command = ["git", "diff", "-w", "--unified=0", "--no-ext-diff", f"{base}...HEAD", "--", *paths]
    output = subprocess.run(command, cwd=root, check=True, text=True, capture_output=True).stdout
    result: dict[Path, set[int]] = {}
    current: Path | None = None
    for line in output.splitlines():
        if line.startswith("+++ b/"):
            current = Path(line[6:])
            continue
        match = HUNK.match(line)
        if not match or current is None:
            continue
        start = int(match.group(1))
        count = int(match.group(2) or "1")
        result.setdefault(current, set()).update(range(start, start + count))
    return {
        path: lines
        for path, lines in result.items()
        if not unchanged_ignoring_whitespace(base, path, root)
    }


def unchanged_ignoring_whitespace(base: str, path: Path, root: Path) -> bool:
    """去掉全部空白后与基线一致的文件只发生了重排，不计入差异覆盖率。

    整仓格式化会把折行/缩进变化表现成逐行新增；``git diff -w`` 仍会把折行合并
    视为结构变化，因此这里按内容（去空白）再过滤一次。
    """
    try:
        head = (root / path).read_text(encoding="utf-8")
        old = subprocess.run(
            ["git", "show", f"{base}:{path}"],
            cwd=root,
            check=True,
            text=True,
            capture_output=True,
        ).stdout
    except (OSError, subprocess.CalledProcessError):
        return False
    return re.sub(r"\s+", "", old) == re.sub(r"\s+", "", head)


def data_carrier_reason(path: Path, root: Path = ROOT) -> str | None:
    """返回数据载体的豁免原因；普通业务类返回 None。

    只豁免整体为数据载体的文件：
    - ``entity`` / ``entities`` 包；
    - 顶层声明带 JPA ``@Entity`` / ``@Embeddable`` / ``@MappedSuperclass``；
    - 顶层只有 record 声明的源文件。
    文件同时包含 record 和普通类时不豁免，避免把普通类的逻辑一起跳过。
    """
    posix = path.as_posix()
    if "src/main/java" not in posix:
        return None
    if "/entity/" in posix or "/entities/" in posix:
        return "entity package"
    try:
        source = (root / path).read_text(encoding="utf-8")
    except OSError:
        return None
    if ENTITY_ANNOTATION.search(source):
        return "JPA entity"
    declarations = TOP_LEVEL_TYPE.findall(source)
    if declarations and all(re.search(r"\brecord\b", declaration) for declaration in declarations):
        return "record"
    return None


def exempt_data_carriers(
    changed: dict[Path, set[int]], root: Path = ROOT
) -> tuple[dict[Path, set[int]], dict[Path, tuple[set[int], str]]]:
    kept: dict[Path, set[int]] = {}
    exempted: dict[Path, tuple[set[int], str]] = {}
    for path, lines in changed.items():
        reason = data_carrier_reason(path, root)
        if reason is None:
            kept[path] = lines
        else:
            exempted[path] = (lines, reason)
    return kept, exempted


def jacoco_lines(report: Path, root: Path = ROOT, module: Path | None = None) -> dict[Path, dict[int, bool]]:
    module = report.parents[3] if module is None else module
    result: dict[Path, dict[int, bool]] = {}
    tree = ET.parse(report)
    for package in tree.getroot().findall("package"):
        package_name = package.attrib["name"]
        for source in package.findall("sourcefile"):
            relative = module / "src/main/java" / package_name / source.attrib["name"]
            try:
                source_path = relative.relative_to(root)
            except ValueError:
                source_path = relative
            entries = result.setdefault(source_path, {})
            for line in source.findall("line"):
                entries[int(line.attrib["nr"])] = int(line.attrib.get("ci", "0")) > 0
    return result


def merge_coverage(target: dict[Path, dict[int, bool]], additional: dict[Path, dict[int, bool]]) -> None:
    for path, lines in additional.items():
        merged = target.setdefault(path, {})
        for number, covered in lines.items():
            merged[number] = merged.get(number, False) or covered


def evaluate(changed: dict[Path, set[int]], coverage: dict[Path, dict[int, bool]]) -> tuple[int, int]:
    covered = total = 0
    for path, lines in changed.items():
        executable = coverage.get(path, {})
        for line_number in lines:
            if line_number not in executable:
                continue
            total += 1
            covered += int(executable[line_number])
    return covered, total


def uncovered_lines(
    changed: dict[Path, set[int]], coverage: dict[Path, dict[int, bool]]
) -> dict[Path, list[int]]:
    result: dict[Path, list[int]] = {}
    for path, lines in changed.items():
        executable = coverage.get(path, {})
        missed = [line for line in sorted(lines) if line in executable and not executable[line]]
        if missed:
            result[path] = missed
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", required=True)
    parser.add_argument("--path", action="append", required=True, dest="paths")
    parser.add_argument("--extra-report", action="append", default=[], metavar="MODULE=XML")
    parser.add_argument("--minimum", type=float, default=0.80)
    args = parser.parse_args()

    changed = changed_lines(args.base, args.paths)
    changed, exempted = exempt_data_carriers(changed)
    for path, (lines, reason) in sorted(exempted.items()):
        print(f"差异覆盖率豁免数据载体：{path}（{reason}，{len(lines)} 行变更）")
    reports = [report for path in args.paths for report in (ROOT / path).glob("target/site/jacoco/jacoco.xml")]
    changed_java = [path for path, lines in changed.items() if lines and "src/main/java" in path.as_posix()]
    if changed_java and not reports:
        print("存在生产 Java 变更，但未找到 JaCoCo XML 报告", file=sys.stderr)
        return 1
    coverage: dict[Path, dict[int, bool]] = {}
    for report in reports:
        merge_coverage(coverage, jacoco_lines(report))
    for item in args.extra_report:
        module, separator, filename = item.partition("=")
        if not separator or module not in args.paths or not Path(filename).is_file():
            print(f"无效或缺失的并行覆盖率报告：{item}", file=sys.stderr)
            return 1
        merge_coverage(coverage, jacoco_lines(Path(filename), module=ROOT / module))
    covered, total = evaluate(changed, coverage)
    if total == 0:
        print("差异覆盖率检查通过：本范围没有变更的可执行 Java 行")
        return 0
    ratio = covered / total
    print(f"差异覆盖率：{covered}/{total} = {ratio:.1%}（最低 {args.minimum:.0%}）")
    if ratio < args.minimum:
        for path, lines in uncovered_lines(changed, coverage).items():
            print(f"未覆盖：{path}:{','.join(map(str, lines))}", file=sys.stderr)
        print("差异覆盖率低于阈值，请补充针对本次变更的测试", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
