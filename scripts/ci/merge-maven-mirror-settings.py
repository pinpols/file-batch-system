#!/usr/bin/env python3
# 用途：将 CI 的 Maven 镜像配置合并写入目标 settings.xml，保留 setup-java 已生成的 servers 等片段。
# 用法：python3 scripts/ci/merge-maven-mirror-settings.py <mirror-settings.xml> <target-settings.xml>
"""合并 Maven mirrors 配置到用户级 settings.xml，避免覆盖 setup-java 预置内容。"""

from __future__ import annotations

import copy
import pathlib
import shutil
import sys
import xml.etree.ElementTree as ET


def _extract_namespace(tag: str) -> str:
    if tag.startswith("{") and "}" in tag:
        return tag[1 : tag.index("}")]
    return ""


def _local_name(tag: str) -> str:
    if tag.startswith("{") and "}" in tag:
        return tag[tag.index("}") + 1 :]
    return tag


def _retag_element(element: ET.Element, namespace: str) -> ET.Element:
    cloned = copy.deepcopy(element)
    for node in cloned.iter():
        local = _local_name(node.tag)
        node.tag = f"{{{namespace}}}{local}" if namespace else local
    return cloned


def _find_child(parent: ET.Element, local_name: str) -> ET.Element | None:
    for child in parent:
        if _local_name(child.tag) == local_name:
            return child
    return None


def _mirror_id(mirror: ET.Element) -> str:
    id_node = _find_child(mirror, "id")
    if id_node is None or id_node.text is None:
        return ""
    return id_node.text.strip()


def merge_mirror_settings(source_path: pathlib.Path, target_path: pathlib.Path) -> int:
    """将 source_path 中的 <mirror> 合并进 target_path，返回新增的 mirror 数量。"""
    if not source_path.is_file():
        raise FileNotFoundError(f"镜像配置文件不存在: {source_path}")

    target_path.parent.mkdir(parents=True, exist_ok=True)
    if not target_path.is_file() or target_path.stat().st_size == 0:
        shutil.copyfile(source_path, target_path)
        source_root = ET.parse(source_path).getroot()
        source_mirrors = _find_child(source_root, "mirrors")
        return len(list(source_mirrors)) if source_mirrors is not None else 0

    source_root = ET.parse(source_path).getroot()
    source_mirrors = _find_child(source_root, "mirrors")
    if source_mirrors is None:
        return 0

    target_tree = ET.parse(target_path)
    target_root = target_tree.getroot()
    target_ns = _extract_namespace(target_root.tag)
    if target_ns:
        ET.register_namespace("", target_ns)

    target_mirrors = _find_child(target_root, "mirrors")
    if target_mirrors is None:
        mirrors_tag = f"{{{target_ns}}}mirrors" if target_ns else "mirrors"
        target_mirrors = ET.SubElement(target_root, mirrors_tag)

    existing_ids = {
        mid for m in target_mirrors if _local_name(m.tag) == "mirror" and (mid := _mirror_id(m))
    }

    added = 0
    for mirror in source_mirrors:
        if _local_name(mirror.tag) != "mirror":
            continue
        mid = _mirror_id(mirror)
        if mid and mid in existing_ids:
            continue
        target_mirrors.append(_retag_element(mirror, target_ns))
        if mid:
            existing_ids.add(mid)
        added += 1

    if added > 0:
        ET.indent(target_tree, space="    ")
        target_tree.write(target_path, encoding="UTF-8", xml_declaration=True)
    return added


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(
            "用法: python3 scripts/ci/merge-maven-mirror-settings.py <mirror-settings.xml> <target-settings.xml>",
            file=sys.stderr,
        )
        return 2
    source = pathlib.Path(argv[1])
    target = pathlib.Path(argv[2])
    added = merge_mirror_settings(source, target)
    print(f"Maven mirror settings synced: target={target} added={added}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
