#!/usr/bin/env python3
# 用途：检查 Console/Orchestrator API schema 与 @JsonProperty 字段统一为 camelCase。
# 用法：在仓库根目录执行 python3 scripts/ci/check-api-field-naming.py [--root <repo>]。
# 扫描域：openapi,java
# 独立规则：字段命名契约与路由/Key 边界规则不同，保留独立诊断。
"""OpenAPI schema 属性、参数名和 @JsonProperty 值不得包含下划线。

Console API 与 Orchestrator 内部 API 的 wire 字段统一为 camelCase；数据库列和
MyBatis 行投影仍可使用 snake_case，但不允许通过 @JsonProperty 把 wire 名重新
写回 snake_case。违规返回 1，环境/解析错误返回 2。
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

try:
    import yaml
except ImportError as exc:  # pragma: no cover
    print("Missing PyYAML. Run: make python-env", file=sys.stderr)
    raise SystemExit(2) from exc

SPEC_PATHS = (
    Path("docs/api/console-api.openapi.yaml"),
    Path("docs/api/orchestrator-internal.openapi.yaml"),
)
JAVA_ROOTS = (
    Path("batch-console-api/src/main/java"),
    Path("batch-orchestrator/src/main/java"),
)
JSON_PROPERTY = re.compile(r'@JsonProperty\s*\(\s*"([^"]*)"\s*\)')


def snake_case(name: str) -> bool:
    return "_" in name


def check_specs(root: Path) -> list[str]:
    violations: list[str] = []
    for relative in SPEC_PATHS:
        path = root / relative
        if not path.is_file():
            raise FileNotFoundError(f"missing OpenAPI spec: {relative}")
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
        schemas = ((document or {}).get("components") or {}).get("schemas") or {}
        for schema_name, schema in schemas.items():
            properties = (schema or {}).get("properties") or {}
            for property_name in properties:
                if snake_case(property_name):
                    violations.append(
                        f"{relative}: schema {schema_name}.{property_name} must be camelCase"
                    )
        parameters = ((document or {}).get("components") or {}).get("parameters") or {}
        for parameter_name, parameter in parameters.items():
            name = (parameter or {}).get("name")
            if isinstance(name, str) and snake_case(name):
                violations.append(
                    f"{relative}: parameter {parameter_name}.name={name} must be camelCase"
                )
    return violations


def check_java(root: Path) -> list[str]:
    violations: list[str] = []
    for relative_root in JAVA_ROOTS:
        source_root = root / relative_root
        if not source_root.is_dir():
            raise FileNotFoundError(f"missing Java source root: {relative_root}")
        for path in source_root.rglob("*.java"):
            for line_number, line in enumerate(
                path.read_text(encoding="utf-8", errors="replace").splitlines(), start=1
            ):
                match = JSON_PROPERTY.search(line)
                if match and snake_case(match.group(1)):
                    violations.append(
                        f"{path.relative_to(root)}:{line_number}: @JsonProperty(\"{match.group(1)}\") must be camelCase"
                    )
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=Path(__file__).resolve().parents[2], type=Path)
    args = parser.parse_args(argv)
    root = args.root.resolve()
    try:
        violations = check_specs(root) + check_java(root)
    except FileNotFoundError as exc:
        print(f"[api-field-naming] {exc}", file=sys.stderr)
        return 2
    if violations:
        for violation in violations:
            print(f"[api-field-naming] {violation}", file=sys.stderr)
        print(f"[api-field-naming] {len(violations)} violation(s)", file=sys.stderr)
        return 1
    print("[api-field-naming] OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
