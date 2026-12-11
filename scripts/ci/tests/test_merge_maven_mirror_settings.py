#!/usr/bin/env python3
# 用途：测试 Maven 镜像 settings.xml 合并脚本。
# 用法：python3 -m unittest scripts/ci/tests/test_merge_maven_mirror_settings.py
"""验证 merge-maven-mirror-settings.py 在无原文件、setup-java 预置文件和重复执行下的行为。"""

from __future__ import annotations

import importlib.util
import pathlib
import tempfile
import unittest
import xml.etree.ElementTree as ET


ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT_PATH = ROOT / "scripts" / "ci" / "merge-maven-mirror-settings.py"
CI_SETTINGS = ROOT / ".github" / "ci-maven-settings.xml"

SPEC = importlib.util.spec_from_file_location("merge_maven_mirror_settings", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class MergeMavenMirrorSettingsTest(unittest.TestCase):
    def test_creates_target_when_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = pathlib.Path(tmp) / ".m2" / "settings.xml"
            added = MODULE.merge_mirror_settings(CI_SETTINGS, target)
            self.assertEqual(added, 1)
            self.assertTrue(target.is_file())
            content = target.read_text(encoding="utf-8")
            self.assertIn("google-maven-central", content)
            self.assertIn("central,maven-central,maven_central", content)

    def test_merges_into_setup_java_settings_preserving_servers(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = pathlib.Path(tmp) / "settings.xml"
            target.write_text(
                """<?xml version="1.0" encoding="UTF-8"?>
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0 http://maven.apache.org/xsd/settings-1.0.0.xsd">
  <servers>
    <server>
      <id>github</id>
      <username>${env.GITHUB_ACTOR}</username>
      <password>${env.GITHUB_TOKEN}</password>
    </server>
  </servers>
</settings>
""",
                encoding="utf-8",
            )
            added = MODULE.merge_mirror_settings(CI_SETTINGS, target)
            self.assertEqual(added, 1)

            root = ET.parse(target).getroot()
            ns = "{http://maven.apache.org/SETTINGS/1.0.0}"
            servers = root.find(f"{ns}servers")
            self.assertIsNotNone(servers)
            server_id = servers.find(f"{ns}server/{ns}id")
            self.assertIsNotNone(server_id)
            self.assertEqual(server_id.text, "github")

            mirrors = root.find(f"{ns}mirrors")
            self.assertIsNotNone(mirrors)
            mirror_id = mirrors.find(f"{ns}mirror/{ns}id")
            mirror_of = mirrors.find(f"{ns}mirror/{ns}mirrorOf")
            self.assertIsNotNone(mirror_id)
            self.assertEqual(mirror_id.text, "google-maven-central")
            self.assertIsNotNone(mirror_of)
            self.assertEqual(mirror_of.text, "central,maven-central,maven_central")

            # 再次执行应保持幂等，不重复追加镜像
            added_again = MODULE.merge_mirror_settings(CI_SETTINGS, target)
            self.assertEqual(added_again, 0)
            mirrors_after = ET.parse(target).getroot().find(f"{ns}mirrors")
            self.assertIsNotNone(mirrors_after)
            self.assertEqual(len(list(mirrors_after)), 1)

    def test_appends_to_existing_mirrors_without_dropping_them(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = pathlib.Path(tmp) / "settings.xml"
            target.write_text(
                """<settings>
  <mirrors>
    <mirror>
      <id>custom-mirror</id>
      <url>https://example.invalid/repo</url>
      <mirrorOf>custom</mirrorOf>
    </mirror>
  </mirrors>
</settings>
""",
                encoding="utf-8",
            )
            added = MODULE.merge_mirror_settings(CI_SETTINGS, target)
            self.assertEqual(added, 1)
            mirrors = ET.parse(target).getroot().find("mirrors")
            self.assertIsNotNone(mirrors)
            ids = [m.findtext("id") for m in mirrors.findall("mirror")]
            self.assertEqual(ids, ["custom-mirror", "google-maven-central"])


if __name__ == "__main__":
    unittest.main()
