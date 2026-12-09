# 用途：验证业务验收场景注册和 dry-run 计划。
# 用法：在仓库根目录执行 python3 -m unittest scripts/local/tests/test_business_acceptance.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "scripts/local/run-business-acceptance.py"
SPEC = importlib.util.spec_from_file_location("business_acceptance", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class BusinessAcceptanceTest(unittest.TestCase):
    def test_registered_scenarios_reference_existing_modules_and_tests(self) -> None:
        self.assertGreaterEqual(len(MODULE.SCENARIOS), 3)
        for name, scenario in MODULE.SCENARIOS.items():
            with self.subTest(scenario=name):
                for module, tests in scenario["module_tests"].items():
                    self.assertTrue((ROOT / module / "pom.xml").is_file(), module)
                    for test_name in tests:
                        matches = list((ROOT / module / "src/test").rglob(f"{test_name}.java"))
                        self.assertTrue(matches, test_name)

    def test_zero_tests_is_failed_even_when_maven_succeeds(self) -> None:
        problems = MODULE.validate_acceptance(
            {"worker": ["LeaseTest"]}, {"tests": 0, "failures": 0, "errors": 0, "executed_classes": {}}, 0
        )
        self.assertTrue(any("没有执行" in problem for problem in problems))
        self.assertTrue(any("缺少指定测试类" in problem for problem in problems))

    def test_missing_class_is_failed(self) -> None:
        problems = MODULE.validate_acceptance(
            {"worker": ["LeaseTest", "ReportTest"]},
            {"tests": 1, "failures": 0, "errors": 0, "executed_classes": {"worker": ["LeaseTest"]}},
            0,
        )
        self.assertEqual(1, len(problems))
        self.assertIn("ReportTest", problems[0])

    def test_complete_report_passes(self) -> None:
        problems = MODULE.validate_acceptance(
            {"worker": ["LeaseTest"]},
            {"tests": 3, "failures": 0, "errors": 0, "executed_classes": {"worker": ["LeaseTest"]}},
            0,
        )
        self.assertEqual([], problems)

    def test_reports_must_match_module_run_and_non_skipped_testcase(self) -> None:
        expected = {"worker": ["LeaseTest"]}
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            worker = root / "worker/target/surefire-reports"
            other = root / "other/target/surefire-reports"
            worker.mkdir(parents=True)
            other.mkdir(parents=True)
            passing = '<testsuite><testcase classname="example.LeaseTest(acceptance-current)"/></testsuite>'
            (other / "TEST-example.LeaseTest-acceptance-current.xml").write_text(passing)
            (worker / "TEST-example.LeaseTest-acceptance-other.xml").write_text(passing)
            report = worker / "TEST-example.LeaseTest-acceptance-current.xml"
            report.write_text(passing.replace("/>", "><skipped/></testcase>"))
            with patch.object(MODULE, "ROOT", root):
                skipped = MODULE.surefire_summary(expected, "acceptance-current")
                report.write_text(passing)
                executed = MODULE.surefire_summary(expected, "acceptance-current")
        self.assertEqual(1, skipped["skipped"])
        self.assertEqual({"worker": []}, skipped["executed_classes"])
        self.assertTrue(MODULE.validate_acceptance(expected, skipped, 0))
        self.assertEqual([], MODULE.validate_acceptance(expected, executed, 0))

    def test_dry_run_does_not_execute_maven(self) -> None:
        result = MODULE.run_scenario("lease-loss-recovery", dry_run=True)
        self.assertEqual("planned", result["status"])
        self.assertIsNone(result["exit_code"])
        self.assertIn("./mvnw", result["command"])


if __name__ == "__main__":
    unittest.main()
