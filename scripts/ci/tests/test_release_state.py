#!/usr/bin/env python3
# 用途：验证 release_state.py 的发布状态机流转、模式校验、失败暂停与人工恢复逻辑。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_release_state.py。
"""验证 scripts/deploy/release_state.py 的状态流转与持久化约束。"""

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
STATE_TOOL = ROOT / "scripts/deploy/release_state.py"


def _run_state(*args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(STATE_TOOL), *args],
        capture_output=True,
        text=True,
        check=False,
    )


class ReleaseStateMachineTest(unittest.TestCase):
    def test_standard_and_coordinated_happy_paths(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            state_file = Path(td) / "release-state.json"
            self.assertEqual(
                _run_state(
                    "init",
                    "--state-file",
                    str(state_file),
                    "--environment",
                    "production",
                    "--release-id",
                    "rel-001",
                    "--mode",
                    "COORDINATED",
                    "--rollout-order",
                    "worker-first",
                ).returncode,
                0,
            )
            for target in (
                "PRECHECK",
                "QUIESCING",
                "DRAINING",
                "MIGRATING",
                "PROMOTING",
                "POSTCHECK",
                "RESUMING",
                "COMPLETED",
            ):
                proc = _run_state("transition", "--state-file", str(state_file), "--to", target)
                self.assertEqual(proc.returncode, 0, msg=proc.stderr)

            payload = json.loads(state_file.read_text(encoding="utf-8"))
            self.assertEqual(payload["state"], "COMPLETED")
            self.assertEqual(payload["mode"], "COORDINATED")
            self.assertEqual(payload["rolloutOrder"], "worker-first")
            self.assertEqual(len(payload["history"]), 9)

    def test_rejects_illegal_transition_and_active_reinit(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            state_file = Path(td) / "release-state.json"
            self.assertEqual(
                _run_state(
                    "init",
                    "--state-file",
                    str(state_file),
                    "--environment",
                    "staging",
                    "--release-id",
                    "rel-002",
                ).returncode,
                0,
            )
            illegal = _run_state("transition", "--state-file", str(state_file), "--to", "COMPLETED")
            self.assertNotEqual(illegal.returncode, 0)
            self.assertIn("illegal release state transition", illegal.stderr)

            reinit = _run_state(
                "init",
                "--state-file",
                str(state_file),
                "--environment",
                "staging",
                "--release-id",
                "rel-003",
            )
            self.assertNotEqual(reinit.returncode, 0)
            self.assertIn("active release state exists", reinit.stderr)

    def test_failure_pause_rollback_and_recovery_paths(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            state_file = Path(td) / "release-state.json"
            _run_state(
                "init",
                "--state-file",
                str(state_file),
                "--environment",
                "production",
                "--release-id",
                "rel-004",
                "--mode",
                "CANARY",
            )
            for target in ("PRECHECK", "CANARY", "VERIFYING"):
                self.assertEqual(
                    _run_state("transition", "--state-file", str(state_file), "--to", target).returncode,
                    0,
                )
            self.assertEqual(
                _run_state("fail", "--state-file", str(state_file), "--reason", "dlq spike").returncode,
                0,
            )
            self.assertEqual(_run_state("pause", "--state-file", str(state_file)).returncode, 0)
            self.assertEqual(
                _run_state("transition", "--state-file", str(state_file), "--to", "ROLLING_BACK").returncode,
                0,
            )
            self.assertEqual(_run_state("mark-recovery", "--state-file", str(state_file)).returncode, 0)
            payload = json.loads(state_file.read_text(encoding="utf-8"))
            self.assertEqual(payload["state"], "RECOVERY_REQUIRED")
            self.assertEqual(payload["failedStage"], "VERIFYING")
            self.assertEqual(payload["failureReason"], "dlq spike")

    def test_post_completed_rollback_success_and_failure_lifecycle(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            state_file = Path(td) / "release-state.json"
            self.assertEqual(
                _run_state(
                    "init",
                    "--state-file",
                    str(state_file),
                    "--environment",
                    "production",
                    "--release-id",
                    "rel-v2",
                ).returncode,
                0,
            )
            for target in ("PRECHECK", "PROMOTING", "POSTCHECK", "COMPLETED"):
                self.assertEqual(
                    _run_state("transition", "--state-file", str(state_file), "--to", target).returncode,
                    0,
                )

            rb_start = _run_state(
                "begin-rollback",
                "--state-file",
                str(state_file),
                "--target-release-id",
                "rel-v1",
                "--note",
                "smoke failed after deploy",
            )
            self.assertEqual(rb_start.returncode, 0, msg=rb_start.stderr)
            in_prog = json.loads(state_file.read_text(encoding="utf-8"))
            self.assertEqual(in_prog["state"], "ROLLING_BACK")
            self.assertEqual(in_prog["rollbackFromReleaseId"], "rel-v2")
            self.assertEqual(in_prog["rollbackToReleaseId"], "rel-v1")
            self.assertEqual(in_prog["rollbackStatus"], "IN_PROGRESS")

            rb_done = _run_state("transition", "--state-file", str(state_file), "--to", "ROLLED_BACK")
            self.assertEqual(rb_done.returncode, 0, msg=rb_done.stderr)
            done = json.loads(state_file.read_text(encoding="utf-8"))
            self.assertEqual(done["state"], "ROLLED_BACK")
            self.assertEqual(done["releaseId"], "rel-v1")
            self.assertEqual(done["rollbackStatus"], "SUCCEEDED")

            illegal = _run_state(
                "begin-rollback",
                "--state-file",
                str(state_file),
                "--target-release-id",
                "rel-v0",
            )
            self.assertNotEqual(illegal.returncode, 0)
            self.assertIn("illegal release state transition", illegal.stderr)


if __name__ == "__main__":
    unittest.main()
