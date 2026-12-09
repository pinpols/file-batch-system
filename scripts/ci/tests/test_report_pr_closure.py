# 用途：验证 PR 收尾的分支清理判定不会误删已前进或证据缺失的分支。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_report_pr_closure.py。
from __future__ import annotations

import importlib.util
import io
import json
import sys
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "report-pr-closure.py"
SPEC = importlib.util.spec_from_file_location("report_pr_closure", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

HEAD = "a" * 40
NEW = "b" * 40
BRANCH = "feature/test"


def assess(local=HEAD, remote=HEAD, occupied=False, errors=None):
    return MODULE.assess_branch_cleanup(
        head_sha=HEAD,
        merge_in_main=True,
        local_tip=local,
        remote_tip=remote,
        worktree_branch_refs=[f"refs/heads/{BRANCH}"] if occupied else [],
        evidence_errors=list(errors or []),
        branch_name=BRANCH,
    )


class ReportPrClosureTest(unittest.TestCase):
    def test_candidate_only_when_both_tips_match_pr_head(self) -> None:
        candidates, problems = assess()
        self.assertEqual([], problems)
        self.assertEqual(1, len(candidates))
        self.assertEqual("true", candidates[0]["local"])
        self.assertEqual("true", candidates[0]["remote"])

    def test_remote_branch_advanced_is_not_cleanable(self) -> None:
        candidates, problems = assess(remote=NEW)
        self.assertEqual([], candidates)
        self.assertTrue(any("远端分支 tip" in problem for problem in problems))

    def test_local_branch_advanced_is_not_cleanable(self) -> None:
        candidates, problems = assess(local=NEW)
        self.assertEqual([], candidates)
        self.assertTrue(any("本地分支 tip" in problem for problem in problems))

    def test_worktree_occupancy_blocks_cleanup(self) -> None:
        candidates, problems = assess(occupied=True)
        self.assertEqual([], candidates)
        self.assertTrue(any("worktree" in problem for problem in problems))

    def test_already_deleted_branches_do_not_create_candidate(self) -> None:
        candidates, problems = assess(local=None, remote=None)
        self.assertEqual([], problems)
        self.assertEqual([], candidates)

    def test_query_error_marks_evidence_missing(self) -> None:
        candidates, problems = assess(errors=["无法查询远端分支"])
        self.assertEqual([], candidates)
        self.assertIn("无法查询远端分支", problems)

    def test_cli_blocks_cleanup_when_live_evidence_is_missing(self) -> None:
        repo = "pinpols/file-batch-system"
        for failure in ("fetch", "worktree", "fork"):
            with self.subTest(failure=failure):
                pr = {
                    "state": "MERGED",
                    "baseRefName": "main",
                    "headRefName": BRANCH,
                    "headRefOid": HEAD,
                    "headRepositoryOwner": {"login": "fork" if failure == "fork" else "pinpols"},
                    "headRepository": {"name": "file-batch-system"},
                    "mergeCommit": {"oid": NEW},
                }
                responses = {
                    "fetch": (128 if failure == "fetch" else 0, ""),
                    "merge-base": (0, ""),
                    "worktree": (128 if failure == "worktree" else 0, ""),
                    "remote": (0, f"git@github.com:{repo}.git"),
                    "rev-parse": (0, HEAD),
                    "ls-remote": (0, f"{HEAD}\trefs/heads/{BRANCH}"),
                }
                github_responses = {
                    ("pr", "view"): pr,
                    ("pr", "checks"): [{"state": "SUCCESS"}],
                    ("run", "list"): [{"conclusion": "success"}],
                    ("repo", "view"): {"nameWithOwner": repo},
                }
                out = io.StringIO()
                with (
                    patch.object(MODULE, "sh", side_effect=lambda command: responses[command[1]]),
                    patch.object(MODULE, "gh_json", side_effect=lambda command: (0, github_responses[tuple(command[1:3])])),
                    patch.object(sys, "argv", ["report-pr-closure.py", "--pr", "1", "--check", "--json"]),
                    redirect_stdout(out),
                ):
                    self.assertEqual(1, MODULE.main())
                self.assertEqual([], json.loads(out.getvalue())["cleanup_candidates"])

    def test_origin_identity_rejects_repository_suffix_and_other_host(self) -> None:
        self.assertEqual("pinpols/file-batch-system", MODULE.github_repository(
            "https://github.com/pinpols/file-batch-system.git"
        ))
        self.assertNotEqual("pinpols/file-batch-system", MODULE.github_repository(
            "https://github.com/pinpols/file-batch-system-fork.git"
        ))
        self.assertIsNone(MODULE.github_repository("https://git.example.org/pinpols/file-batch-system.git"))


if __name__ == "__main__":
    unittest.main()
