# 用途：验证项目结构报告能发现 reactor、模块归属与未登记路径。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_project_structure_report.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "report-project-structure.py"
SPEC = importlib.util.spec_from_file_location("project_structure_report", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class ProjectStructureReportTest(unittest.TestCase):
    def test_discovers_reactor_and_independent_toolchains(self) -> None:
        modules = {str(item["path"]): item for item in MODULE.discover_reactor()}
        self.assertIn("batch-worker", modules)
        self.assertIn("batch-worker/dispatch", modules)
        self.assertIn("sdk/java/core", modules)
        self.assertEqual("jar", modules["batch-worker/dispatch"]["packaging"])
        self.assertEqual("aggregator", modules["batch-worker"]["kind"])

    def test_maps_paths_to_leaf_module_and_area(self) -> None:
        report = MODULE.build_report()
        mapper = MODULE.query_path(
            report, "batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml"
        )
        self.assertEqual("batch-worker/dispatch", mapper["module"])
        self.assertEqual("batch-worker/dispatch/pom.xml", mapper["build_entry"])
        workflow = MODULE.query_path(report, ".github/workflows/pr-gate.yml")
        self.assertEqual("ci", workflow["area"])
        docs = MODULE.query_path(report, "docs/architecture/project-structure.md")
        self.assertEqual("documentation", docs["area"])

    def test_clean_report_has_no_unmapped_paths(self) -> None:
        report = MODULE.build_report()
        self.assertEqual([], report["excluded_tracked_files"])
        self.assertEqual([], report["unmapped_tracked_files"])
        self.assertEqual([], MODULE.check_report(report))

    def test_missing_declared_module_is_reported_with_parent_pom(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "pom.xml").write_text(
                "<project><artifactId>root</artifactId><packaging>pom</packaging>"
                "<modules><module>absent</module></modules></project>",
                encoding="utf-8",
            )
            modules = MODULE.discover_reactor(root)
        missing = [item for item in modules if item["kind"] == "missing"]
        self.assertEqual(1, len(missing))
        self.assertEqual("absent", missing[0]["path"])
        self.assertEqual("pom.xml", missing[0]["declared_by"])

    def test_check_mode_reports_missing_module_directory(self) -> None:
        errors = MODULE.check_report(
            {
                "modules": [
                    {"build_entry": "missing-module/pom.xml"},
                    {"kind": "missing", "path": "absent", "declared_by": "pom.xml"},
                ],
                "excluded_tracked_files": ["target/generated.java"],
                "unmapped_tracked_files": ["new-top-level/file.txt"],
            }
        )
        self.assertEqual(4, len(errors))


if __name__ == "__main__":
    unittest.main()
