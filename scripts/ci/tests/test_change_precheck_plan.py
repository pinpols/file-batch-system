# 用途：验证变更预检计划的模块归属、门禁与生成物路由。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_change_precheck_plan.py。
from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "plan-change-precheck.py"
SPEC = importlib.util.spec_from_file_location("change_precheck_plan", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def gate_ids(items: list[dict[str, str]]) -> set[str]:
    return {item["id"] for item in items}


class ChangePrecheckPlanTest(unittest.TestCase):
    def test_mapper_change_routes_module_and_guard(self) -> None:
        result = MODULE.plan(
            ["batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml"]
        )
        self.assertIn("batch-worker/dispatch", result["affected_modules"])
        self.assertIn("PRE_COMMIT_MAPPER_STATUS_WRITE", gate_ids(result["commit_gates"]))
        self.assertIn("PRE_PUSH_JAVA_GOVERNANCE", gate_ids(result["push_gates"]))
        self.assertNotIn("PRE_PUSH_DATABASE", gate_ids(result["push_gates"]))

    def test_docs_change_keeps_code_gates_out(self) -> None:
        result = MODULE.plan(["docs/runbook/ci.md"])
        self.assertIn("PRE_COMMIT_DOCS_STRUCTURE", gate_ids(result["commit_gates"]))
        self.assertNotIn("PRE_COMMIT_SPOTLESS", gate_ids(result["commit_gates"]))
        self.assertIn("documentation", MODULE.STRUCTURE.area_for("docs/runbook/ci.md"))

    def test_workflow_change_routes_action_gates(self) -> None:
        result = MODULE.plan([".github/workflows/pr-gate.yml"])
        gates = gate_ids(result["commit_gates"])
        self.assertIn("PRE_COMMIT_ACTIONLINT", gates)
        self.assertIn("PRE_COMMIT_ACTION_PINNING", gates)
        self.assertIn("ci", MODULE.STRUCTURE.area_for(".github/workflows/pr-gate.yml"))

    def test_java_change_requests_generated_inventory_and_loc(self) -> None:
        result = MODULE.plan(
            ["batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/Example.java"]
        )
        artifacts = gate_ids(result["generated_artifacts"])
        self.assertIn("docs/stats/loc-current-lean.md", artifacts)
        self.assertIn("docs/stats/java-readability-inventory.md", artifacts)
        self.assertIn("PRE_COMMIT_SPOTLESS", gate_ids(result["commit_gates"]))

    def test_unknown_path_preserves_conservative_marker(self) -> None:
        result = MODULE.plan(["new-top-level/source.bin"])
        self.assertIn("unknown", result["scopes"])
        self.assertTrue(result["policy"].startswith("未知路径"))


if __name__ == "__main__":
    unittest.main()
