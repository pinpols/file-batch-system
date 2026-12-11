# 用途：验证变更预检计划的模块归属、门禁与生成物路由。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_change_precheck_plan.py。
from __future__ import annotations

import importlib.util
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "plan-change-precheck.py"
SPEC = importlib.util.spec_from_file_location("change_precheck_plan", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def gate_ids(items: list[dict[str, str]]) -> set[str]:
    return {item["id"] for item in items}


def executed_gate_ids(script: str) -> set[str]:
    text = (Path(__file__).resolve().parents[3] / script).read_text(encoding="utf-8")
    return set(re.findall(r"(?:gate_run|gate_skip|decision|gate_decision_record) ([A-Z_][A-Z0-9_]*)", text))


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
            ["batch-common/src/main/java/io/github/pinpols/batch/common/utils/EmptyValues.java"]
        )
        artifacts = gate_ids(result["generated_artifacts"])
        self.assertIn("docs/stats/loc-current-lean.md", artifacts)
        self.assertIn("docs/stats/java-readability-inventory.md", artifacts)
        self.assertIn("PRE_COMMIT_SPOTLESS", gate_ids(result["commit_gates"]))

    def test_unknown_path_preserves_conservative_marker(self) -> None:
        result = MODULE.plan(["new-top-level/source.bin"])
        self.assertIn("unknown", result["scopes"])
        self.assertIn("未知路径", result["policy"])


    def test_shared_action_change_routes_action_gates(self) -> None:
        result = MODULE.plan([".github/actions/setup-build-env/action.yml"])
        gates = gate_ids(result["commit_gates"])
        self.assertIn("PRE_COMMIT_ACTIONLINT", gates)
        self.assertIn("PRE_COMMIT_ACTION_PINNING", gates)

    def test_new_module_change_routes_dependency_and_maven_gates(self) -> None:
        result = MODULE.plan(["new-module/pom.xml"])
        self.assertIn("PRE_COMMIT_DEPENDENCY_BOUNDARIES", gate_ids(result["commit_gates"]))
        self.assertIn("docs/stats/loc-current-lean.md", gate_ids(result["generated_artifacts"]))

    def test_rename_keeps_java_gates_for_added_path(self) -> None:
        result = MODULE.plan(
            [
                "batch-common/src/test/java/io/github/pinpols/batch/common/model/RenamedHelper.java",
                "batch-common/src/test/java/io/github/pinpols/batch/common/model/PageRequestTest.java",
            ]
        )
        gates = gate_ids(result["commit_gates"])
        self.assertIn("PRE_COMMIT_SPOTLESS", gates)
        self.assertIn("PRE_COMMIT_TEST_CONVENTIONS", gates)

    def test_deleted_source_path_keeps_push_scope_without_java_gates(self) -> None:
        result = MODULE.plan(["batch-common/src/main/java/io/github/pinpols/batch/common/Deleted.java"])
        self.assertIn("PRE_PUSH_SCOPE", gate_ids(result["push_gates"]))
        self.assertNotIn("PRE_COMMIT_SPOTLESS", gate_ids(result["commit_gates"]))

    def test_plan_gates_come_from_executed_registry(self) -> None:
        cases = [
            (".github/workflows/pr-gate.yml", "commit", "scripts/local/pre-commit-checks.sh"),
            ("batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml", "push", "scripts/local/pre-push-sdk-checks.sh"),
        ]
        for path, kind, script in cases:
            result = MODULE.plan([path])
            planned = gate_ids(result[f"{kind}_gates"])
            self.assertTrue(planned <= executed_gate_ids(script), planned - executed_gate_ids(script))

    def test_push_plan_uses_git_config_sources_without_running_checks(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for script in (
                "scripts/local/pre-commit-checks.sh",
                "scripts/local/pre-push-sdk-checks.sh",
                "scripts/lib/gate-result.sh",
                "scripts/lib/python-runtime.sh",
            ):
                destination = root / script
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(MODULE.ROOT / script, destination)
            checks = root / "scripts/ci"
            checks.mkdir()
            for name in ("check-config-defaults-sync.py", "check-helm-env-sync.py"):
                (checks / name).write_text("from pathlib import Path\nPath(__file__).with_suffix('.ran').touch()\n")

            def git(*args: str) -> str:
                return subprocess.check_output(["git", *args], cwd=root, text=True).strip()

            git("init", "-q")
            source = root / "Settings.java"
            source.write_text("class Settings {}\n")
            git("add", source.name)
            git("-c", "user.name=Plan Test", "-c", "user.email=plan@example.test", "commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            source.write_text("@ConfigurationProperties class Settings {}\n")
            git("add", source.name)
            source.write_text("class Settings {}\n")

            with patch.object(MODULE, "ROOT", root):
                staged = MODULE.executor_decisions("push", [source.name, "application.yml"], ["java", "config"])
                git("-c", "user.name=Plan Test", "-c", "user.email=plan@example.test", "commit", "-qm", "add config")
                added = git("rev-parse", "HEAD")
                git("add", source.name)
                git("-c", "user.name=Plan Test", "-c", "user.email=plan@example.test", "commit", "-qm", "remove config")
                removed = git("rev-parse", "HEAD")
                source.write_text("class DirtyWorkingTree {}\n")
                added_plan = MODULE.executor_decisions("push", [source.name], ["java"], (base, added))
                removed_plan = MODULE.executor_decisions("push", [source.name], ["java"], (added, removed))
                commit_plan = MODULE.executor_decisions("commit", [source.name], ["java"], (added, removed))
                source.unlink()
                historical_plan = MODULE.executor_decisions("commit", [source.name], ["java"], (base, added))

            self.assertFalse(list(checks.glob("*.ran")))
            # 配置默认值/Helm/配置登记表已前移至 pre-commit，pre-push 不再重复执行（两层零重叠）。
            self.assertNotIn("PRE_PUSH_CONFIG_DEFAULTS_SYNC", gate_ids(staged))
            self.assertNotIn("PRE_PUSH_HELM_ENV_SYNC", gate_ids(staged))
            for result in (staged, added_plan, removed_plan):
                self.assertNotIn("PRE_PUSH_CONFIG_GOVERNANCE", gate_ids(result))
                self.assertIn("PRE_PUSH_EMPTY_CHECKS", gate_ids(result))
            for result in (commit_plan, historical_plan):
                self.assertIn("PRE_COMMIT_SPOTLESS", gate_ids(result))
                self.assertIn("PRE_COMMIT_CONFIG_GOVERNANCE_SYNC", gate_ids(result))

if __name__ == "__main__":
    unittest.main()
