#!/usr/bin/env python3
# 用途：阻止 Shell 脚本新增内联 SQL，并约束历史债务只能减少。
# 用法：在仓库根目录执行 python3 scripts/ci/check-sql-config-boundaries.py；参数与前置环境见下方说明及所属 README。
"""阻止 Shell 脚本新增内联 SQL，并约束历史债务只能减少。"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
BASELINE_FILE = ROOT / "scripts/ci/baselines/sql-inline-baseline.tsv"
SCAN_ROOTS = (ROOT / "scripts", ROOT / "load-tests", ROOT / "deploy")
EXCLUDED_FILES = {Path("scripts/ci/check-sql-config-boundaries.sh")}
GATE_CODE = "SQL_CONFIG_BOUNDARIES"
GATE_NAME = "SQL/配置边界"

PSQL_COMMAND = re.compile(
    r"\bpsql(?:_[A-Za-z0-9_]+)?\b(?:(?![|;&<>]).)*?(?:^|\s)-[A-Za-z]*c(?:\s|$)",
    re.IGNORECASE,
)
SQL_HEREDOC = re.compile(r"<<-?\s*['\"]?(?:SQL|EOSQL)['\"]?\s*$", re.IGNORECASE)
SQL_STATEMENT = re.compile(
    r"(?:^|[\"'`])\s*(?:"
    r"select(?:\s+|$)|insert\s+into\s+|update\s+[A-Za-z_$\"'{]|delete\s+from\s+|"
    r"truncate\s+(?:table\s+)?|create\s+(?:temp(?:orary)?\s+)?table\s+|"
    r"alter\s+table\s+|drop\s+table\s+|do\s+\$[A-Za-z_]*\$|"
    r"with\s+[A-Za-z_][A-Za-z0-9_]*\s+as\s*\()",
    re.IGNORECASE,
)
SQL_CONSTRUCTOR = re.compile(r"\bjsonb_build_(?:object|array)\s*\(", re.IGNORECASE)
IGNORED_COMMAND = re.compile(r"^\s*(?:#|echo\b|printf\b|log\b|curl\b)")
IGNORE_MARKER = "sql-boundary: ignore"
DOCKER_EXEC_PREFIX = re.compile(r'["\']docker["\']\s*,\s*["\']exec["\']\s*,')


def shell_files() -> list[Path]:
    files: list[Path] = []
    for scan_root in SCAN_ROOTS:
        files.extend(scan_root.rglob("*.sh"))
    return sorted(path for path in files if path.relative_to(ROOT) not in EXCLUDED_FILES)


def matched_lines(path: Path) -> list[tuple[int, str]]:
    matches: list[tuple[int, str]] = []
    for line_number, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
        if IGNORE_MARKER in line or IGNORED_COMMAND.match(line):
            continue
        if PSQL_COMMAND.search(line) or SQL_HEREDOC.search(line) or SQL_STATEMENT.search(line) or SQL_CONSTRUCTOR.search(line):
            matches.append((line_number, line.strip()))
    return matches


def current_inventory() -> dict[str, list[tuple[int, str]]]:
    inventory: dict[str, list[tuple[int, str]]] = {}
    for path in shell_files():
        matches = matched_lines(path)
        if matches:
            inventory[path.relative_to(ROOT).as_posix()] = matches
    return inventory


def unsafe_psql_transport_lines(path: Path) -> list[tuple[int, str]]:
    """检测嵌入式 Python 中漏掉 ``docker exec -i`` 的 psql 调用。"""
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    matches: list[tuple[int, str]] = []
    for index, line in enumerate(lines):
        prefix = DOCKER_EXEC_PREFIX.search(line)
        if prefix is None:
            continue
        command = " ".join(lines[index : index + 8])
        first_argument = command[prefix.end() :].lstrip()
        if re.match(r'["\']-i["\']\s*,', first_argument):
            continue
        list_end = command.find("]")
        if list_end >= 0:
            command = command[:list_end]
        if re.search(r'["\']psql["\']', command):
            matches.append((index + 1, line.strip()))
    return matches


def unsafe_psql_transport_inventory() -> dict[str, list[tuple[int, str]]]:
    inventory: dict[str, list[tuple[int, str]]] = {}
    for path in shell_files():
        matches = unsafe_psql_transport_lines(path)
        if matches:
            inventory[path.relative_to(ROOT).as_posix()] = matches
    return inventory


def parse_baseline(content: str, source: str) -> dict[str, int]:
    baseline: dict[str, int] = {}
    for line_number, raw_line in enumerate(content.splitlines(), 1):
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 2 or not parts[1].isdigit():
            raise SystemExit(f"invalid baseline line {source}:{line_number}: {raw_line}")
        path, count_text = parts
        if path in baseline:
            raise SystemExit(f"duplicate baseline path at {source}:{line_number}: {path}")
        baseline[path] = int(count_text)
    return baseline


def read_baseline() -> dict[str, int]:
    if not BASELINE_FILE.is_file():
        return {}
    return parse_baseline(
        BASELINE_FILE.read_text(encoding="utf-8"),
        BASELINE_FILE.relative_to(ROOT).as_posix(),
    )


def read_base_baseline() -> dict[str, int] | None:
    base_ref = os.environ.get("GUARD_BASE")
    if not base_ref:
        return None
    # 当前基线已删除时不再有历史预算可比，缺基线即硬门禁；只有当前基线存在时
    # 才要求目标分支预算可读，避免静默取消防增长比较。
    if not BASELINE_FILE.is_file():
        return {}
    # 目录迁移期间目标分支仍可能使用旧路径；缺少新路径不能取消防增长比较。
    for baseline_path in (
        BASELINE_FILE.relative_to(ROOT).as_posix(),
        "scripts/ci/sql-inline-baseline.tsv",
    ):
        result = subprocess.run(
            ["git", "show", f"{base_ref}:{baseline_path}"],
            cwd=ROOT, check=False, capture_output=True, text=True,
        )
        if result.returncode == 0:
            return parse_baseline(result.stdout, f"{base_ref}:{baseline_path}")
    raise SystemExit(f"cannot read SQL boundary baseline from {base_ref}; restore the base revision before retrying")


def print_inventory(inventory: dict[str, list[tuple[int, str]]]) -> None:
    for path, matches in inventory.items():
        print(f"{path}\t{len(matches)}")


def check(inventory: dict[str, list[tuple[int, str]]], baseline: dict[str, int]) -> int:
    failed = False
    for path, matches in unsafe_psql_transport_inventory().items():
        failed = True
        print(
            f"SQL transport violation: {path} uses docker exec psql without -i",
            file=sys.stderr,
        )
        for line_number, line in matches:
            print(f"  {line_number}: {line}", file=sys.stderr)

    for path in sorted(set(inventory) | set(baseline)):
        matches = inventory.get(path, [])
        current = len(matches)
        budget = baseline.get(path, 0)
        if current == budget:
            continue
        failed = True
        if current > budget:
            print(f"SQL/config boundary violation: {path} has {current} match(es), budget={budget}", file=sys.stderr)
            for line_number, line in matches:
                print(f"  {line_number}: {line}", file=sys.stderr)
        else:
            print(f"stale SQL boundary baseline: {path} has {current} match(es), budget={budget}; lower the baseline", file=sys.stderr)

    base_baseline = read_base_baseline()
    if base_baseline is not None:
        for path, budget in sorted(baseline.items()):
            base_budget = base_baseline.get(path, 0)
            if budget > base_budget:
                failed = True
                print(
                    f"SQL boundary baseline increase is forbidden: {path} {base_budget} -> {budget}",
                    file=sys.stderr,
                )

    if failed:
        print(
            f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME} | exit_code=1\n"
            "\n不要在 Shell 脚本中新增内联 SQL，也不要提高历史基线。"
            "将 SQL 放入对应 sql 目录，并通过 psql -v 绑定值；"
            "只有确认不是可执行 SQL 的文本才可使用 sql-boundary: ignore 注释。",
            file=sys.stderr,
        )
        return 1

    total = sum(len(matches) for matches in inventory.values())
    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME} | historical_matches={total} files={len(inventory)}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--print-current", action="store_true", help="输出当前按文件统计，供人工下调基线")
    args = parser.parse_args()
    inventory = current_inventory()
    if args.print_current:
        print_inventory(inventory)
        return 0
    return check(inventory, read_baseline())


if __name__ == "__main__":
    raise SystemExit(main())
