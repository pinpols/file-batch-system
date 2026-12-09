# 用途：验证分片测试执行对账能识别缺报告、全跳过、错模块和旧报告。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_check_shard_test_execution。
from __future__ import annotations

import importlib.util
import json
import os
import shutil
import tempfile
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-shard-test-execution.py"
SPEC = importlib.util.spec_from_file_location("shard_execution", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def suite_xml(tests: int, skipped: int = 0, failures: int = 0, errors: int = 0) -> str:
    cases = []
    for index in range(tests):
        state = ""
        if index < skipped:
            state = "<skipped/>"
        elif index < skipped + failures:
            state = "<failure message=\"boom\"/>"
        elif index < skipped + failures + errors:
            state = "<error message=\"boom\"/>"
        cases.append(f"<testcase name=\"case{index}\">{state}</testcase>")
    return (
        f"<testsuite name=\"Sample\" tests=\"{tests}\" skipped=\"{skipped}\" "
        f"failures=\"{failures}\" errors=\"{errors}\">" + "".join(cases) + "</testsuite>"
    )


class ShardExecutionCheckTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = Path(tempfile.mkdtemp(prefix="shard-execution-"))
        self.module = "batch-common"
        test_root = self.temp / self.module / "src/test/java/io/example"
        test_root.mkdir(parents=True)
        (test_root / "SampleTest.java").write_text("package io.example;\nclass SampleTest {}\n", encoding="utf-8")
        (test_root / "SkipTest.java").write_text("package io.example;\nclass SkipTest {}\n", encoding="utf-8")
        (test_root / "OtherIntegrationTest.java").write_text(
            "package io.example;\nclass OtherIntegrationTest {}\n", encoding="utf-8"
        )
        self.critical = self.temp / "critical.json"
        self.critical.write_text(
            json.dumps({"shard": [{"class": "io.example.SampleTest", "reason": "关键测试"}]}),
            encoding="utf-8",
        )
        self.exemptions = self.temp / "exemptions.json"
        self.exemptions.write_text(json.dumps({}), encoding="utf-8")
        self.old_root = MODULE.ROOT
        MODULE.ROOT = self.temp
        self.reports = self.temp / "reports"
        self.artifact = "artifact"
        self.reports.mkdir()

    def tearDown(self) -> None:
        MODULE.ROOT = self.old_root
        shutil.rmtree(self.temp, ignore_errors=True)

    def write_report(self, content: str, directory: Path | None = None, name: str = "SampleTest") -> Path:
        target = directory or (self.reports / self.artifact / self.module / "target/surefire-reports")
        target.mkdir(parents=True, exist_ok=True)
        path = target / f"TEST-io.example.{name}.xml"
        path.write_text(content, encoding="utf-8")
        return path

    def run_check(self, *extra: str) -> int:
        argv = [
            "--reports-root",
            str(self.reports),
            "--shard",
            f"shard={self.artifact}={self.module}",
            "--critical-tests",
            str(self.critical),
            "--exemptions",
            str(self.exemptions),
            *extra,
        ]
        old_argv = os.sys.argv
        os.sys.argv = ["check-shard-test-execution.py", *argv]
        try:
            return MODULE.main()
        finally:
            os.sys.argv = old_argv

    def test_passes_when_expected_classes_executed(self) -> None:
        self.write_report(suite_xml(2))
        self.assertEqual(self.run_check(), 0)

    def test_fails_when_report_missing(self) -> None:
        self.assertEqual(self.run_check(), 1)

    def test_fails_when_shard_has_no_critical_tests(self) -> None:
        self.write_report(suite_xml(1))
        for manifest in ({}, {"shard": []}):
            with self.subTest(manifest=manifest):
                self.critical.write_text(json.dumps(manifest), encoding="utf-8")
                self.assertEqual(self.run_check(), 1)

    def test_fails_when_all_cases_skipped(self) -> None:
        self.write_report(suite_xml(2, skipped=2))
        self.assertEqual(self.run_check(), 1)

    def test_fails_when_report_belongs_to_other_artifact(self) -> None:
        (self.reports / self.artifact).mkdir(parents=True, exist_ok=True)
        self.write_report(suite_xml(1), self.reports / "other-artifact" / self.module / "target/surefire-reports")
        self.assertEqual(self.run_check(), 1)

    def test_fails_when_report_is_stale(self) -> None:
        path = self.write_report(suite_xml(1))
        old = time.time() - 7200
        os.utime(path, (old, old))
        self.assertEqual(self.run_check("--max-age-seconds", "60"), 1)

    def test_exemption_skips_environment_gated_class(self) -> None:
        self.write_report(suite_xml(1))
        self.critical.write_text(
            json.dumps({"shard": [
                {"class": "io.example.SampleTest", "reason": "关键测试"},
                {"class": "io.example.SkipTest", "reason": "环境门控"},
            ]}),
            encoding="utf-8",
        )
        self.exemptions.write_text(
            json.dumps({"shard": [{"class": "io.example.SkipTest", "reason": "需要实库"}]}),
            encoding="utf-8",
        )
        self.assertEqual(self.run_check(), 0)

    def test_all_classes_mode_checks_skipped_source(self) -> None:
        self.write_report(suite_xml(1))
        self.assertEqual(self.run_check("--all-classes"), 1)


class ShardManifestTest(unittest.TestCase):
    def test_manifest_classes_exist_in_repository(self) -> None:
        manifest = json.loads((Path(__file__).resolve().parents[1] / "shard-critical-tests.json").read_text(encoding="utf-8"))
        for shard, entries in manifest.items():
            self.assertTrue(shard.startswith("unit-it-"), shard)
            for entry in entries:
                self.assertTrue(entry.get("reason"), entry)
                simple = entry["class"].rsplit(".", 1)[-1] + ".java"
                self.assertTrue(list((Path(__file__).resolve().parents[3]).rglob(simple)), entry["class"])


if __name__ == "__main__":
    unittest.main()
