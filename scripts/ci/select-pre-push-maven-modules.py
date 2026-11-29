#!/usr/bin/env python3
# 用途：把分支中的 Java 和 Maven 文件映射到根 reactor 的实际 POM 路径。
# 用法：从仓库根目录执行 python3 scripts/ci/select-pre-push-maven-modules.py，stdin 每行一个变更路径。
"""输出受影响模块，每行一个；单独的点表示整个根 reactor。"""

from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def reactor_modules(directory: Path) -> set[Path]:
    project = ET.parse(directory / "pom.xml").getroot()
    modules = {directory}
    for module in project.findall("./{*}modules/{*}module"):
        if module.text:
            modules.update(reactor_modules(directory / module.text.strip()))
    return modules


def select_modules(changed_paths: list[str]) -> list[str]:
    modules = reactor_modules(Path("."))
    selected: set[Path] = set()
    for name in changed_paths:
        path = Path(name)
        if name in {"pom.xml", "mvnw", "mvnw.cmd"} or name.startswith(".mvn/"):
            return ["."]
        if name.startswith("load-tests/"):
            continue
        if path.name != "pom.xml" and path.suffix != ".java":
            continue
        module = next((parent for parent in path.parents if parent in modules), Path("."))
        if module == Path("."):
            # 模块迁移、移除和未登记路径应保守检查整个根 reactor。
            return ["."]
        if path.name == "pom.xml":
            selected.update(child for child in modules if module in child.parents)
        selected.add(module)
    return sorted(module.as_posix() for module in selected)


if __name__ == "__main__":
    for project in select_modules(sys.stdin.read().splitlines()):
        print(project)
