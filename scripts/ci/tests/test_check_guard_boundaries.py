# 用途：验证四边界守卫登记检查能识别缺失守卫、缺失脚本和治理入口漂移。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_check_guard_boundaries。
from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-guard-boundaries.py"
SPEC = importlib.util.spec_from_file_location("guard_boundaries", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class GuardBoundariesTest(unittest.TestCase):
    def test_repository_manifest_passes(self) -> None:
        self.assertEqual(MODULE.check_manifest(), [])

    def test_missing_guard_class_fails(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "manifest.json"
            path.write_text(
                json.dumps({"boundaries": [{"name": "controller", "description": "x", "tests": ["io.example.AbsentArchTest"]}]}),
                encoding="utf-8",
            )
            self.assertTrue(MODULE.check_manifest(path))

    def test_empty_boundary_fails(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "manifest.json"
            path.write_text(
                json.dumps({"boundaries": [{"name": "sdk", "description": "x", "tests": [], "scripts": []}]}),
                encoding="utf-8",
            )
            self.assertTrue(MODULE.check_manifest(path))

    def test_wrong_package_and_removed_boundary_fail_independently(self) -> None:
        manifest = json.loads(MODULE.MANIFEST.read_text(encoding="utf-8"))
        first = manifest["boundaries"][0]
        original = first["tests"][0]
        first["tests"][0] = "io.example." + original.rsplit(".", 1)[-1]
        removed = manifest["boundaries"].pop()
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "manifest.json"
            path.write_text(json.dumps(manifest), encoding="utf-8")
            problems = MODULE.check_manifest(path)
        self.assertTrue(any(first["tests"][0] in problem for problem in problems))
        self.assertIn(f"缺少边界: {removed['name']}", problems)


if __name__ == "__main__":
    unittest.main()
