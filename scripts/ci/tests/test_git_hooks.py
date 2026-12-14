#!/usr/bin/env python3
# 用途：验证 pre-push 钩子按实际待推提交与基线检查，而不是当前 HEAD。
# 用法：python3 -m unittest scripts/ci/tests/test_git_hooks.py
"""Git 钩子快照测试：待推 SHA、基线、多 ref 去重。"""

from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]


def run(command: list[str], cwd: Path, check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(command, cwd=cwd, check=check, text=True, capture_output=True)


class PrePushHookSnapshotTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.repo = Path(self.temp_dir.name)
        run(["git", "init", "-q", "-b", "main"], self.repo)
        run(["git", "config", "user.email", "hook@test"], self.repo)
        run(["git", "config", "user.name", "hook"], self.repo)
        (self.repo / "root.txt").write_text("root\n", encoding="utf-8")
        run(["git", "add", "."], self.repo)
        run(["git", "commit", "-q", "-m", "root"], self.repo)
        self.base = self.rev("HEAD")
        (self.repo / "feature.txt").write_text("feature\n", encoding="utf-8")
        run(["git", "add", "."], self.repo)
        run(["git", "commit", "-q", "-m", "feature"], self.repo)
        self.feature = self.rev("HEAD")
        (self.repo / "head-only.txt").write_text("head\n", encoding="utf-8")
        run(["git", "add", "."], self.repo)
        run(["git", "commit", "-q", "-m", "head-only"], self.repo)
        self.head = self.rev("HEAD")
        run(["git", "update-ref", "refs/remotes/origin/main", self.base], self.repo)
        hook_dir = self.repo / ".githooks"
        hook_dir.mkdir()
        (hook_dir / "pre-push").write_text(
            (ROOT / ".githooks" / "pre-push").read_text(encoding="utf-8"), encoding="utf-8"
        )
        (hook_dir / "pre-push").chmod(0o755)
        (self.repo / "scripts" / "ci").mkdir(parents=True)
        (self.repo / "scripts" / "lib").mkdir(parents=True)
        for relative in ("scripts/ci/run-gate.sh", "scripts/lib/gate-result.sh"):
            source = ROOT / relative
            target = self.repo / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source.read_text(encoding="utf-8"), encoding="utf-8")
        self.log = self.repo / "checks.log"
        self.stub = self.repo / "stub-check.sh"
        self.stub.write_text(
            '#!/usr/bin/env bash\nprintf "%s|%s|%s\\n" "$PRE_PUSH_HEAD" "$PRE_PUSH_BASE" "$PRE_PUSH_REF" >> "$PRE_PUSH_STUB_LOG"\n',
            encoding="utf-8",
        )
        self.stub.chmod(0o755)

    def tearDown(self) -> None:
        self.temp_dir.cleanup()

    def rev(self, ref: str) -> str:
        return run(["git", "rev-parse", ref], self.repo).stdout.strip()

    def push_raw(self, refs: list[tuple[str, str, str]]) -> subprocess.CompletedProcess[str]:
        stdin = "".join(f"refs/heads/{name} {sha} refs/heads/{name} {remote}\n" for name, sha, remote in refs)
        environment = dict(os.environ)
        environment["PRE_PUSH_CHECKS_SCRIPT"] = str(self.stub)
        environment["PRE_PUSH_STUB_LOG"] = str(self.log)
        return subprocess.run(
            ["bash", ".githooks/pre-push"],
            cwd=self.repo,
            input=stdin,
            text=True,
            capture_output=True,
            env=environment,
        )

    def push(self, refs: list[tuple[str, str, str]]) -> None:
        result = self.push_raw(refs)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_checks_pushed_sha_instead_of_current_head(self) -> None:
        self.push([("feature", self.feature, "0" * 40)])

        self.assertEqual(
            f"{self.feature}|{self.base}|refs/heads/feature",
            self.log.read_text(encoding="utf-8").strip(),
        )

    def test_rejects_when_baseline_is_missing(self) -> None:
        run(["git", "update-ref", "-d", "refs/remotes/origin/main"], self.repo)

        result = self.push_raw([("feature", self.feature, "0" * 40)])

        self.assertEqual(2, result.returncode)
        self.assertIn("PRE_PUSH_SCOPE", result.stdout + result.stderr)
        self.assertFalse(self.log.exists())

    def test_checks_each_ref_once(self) -> None:
        self.push(
            [
                ("feature", self.feature, "0" * 40),
                ("feature", self.feature, "0" * 40),
                ("head-only", self.head, "0" * 40),
            ]
        )

        calls = self.log.read_text(encoding="utf-8").strip().splitlines()
        self.assertEqual(2, len(calls))
        self.assertEqual(
            f"{self.feature}|{self.base}|refs/heads/feature",
            calls[0],
        )
        self.assertEqual(f"{self.head}|{self.base}|refs/heads/head-only", calls[1])


class PreCommitSnapshotTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.repo = Path(self.temp_dir.name)
        run(["git", "init", "-q", "-b", "main"], self.repo)
        run(["git", "config", "user.email", "hook@test"], self.repo)
        run(["git", "config", "user.name", "hook"], self.repo)
        for relative in (
            "scripts/local/pre-commit-checks.sh",
            "scripts/lib/python-runtime.sh",
            "scripts/lib/gate-result.sh",
            "scripts/ci/detect-change-scope.py",
        ):
            source = ROOT / relative
            target = self.repo / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source.read_text(encoding="utf-8"), encoding="utf-8")
        self.java_file = self.repo / "module/src/main/java/Example.java"
        self.java_file.parent.mkdir(parents=True)
        self.java_file.write_text("class Example {}\n", encoding="utf-8")
        run(["git", "add", "."], self.repo)
        run(["git", "commit", "-q", "-m", "base"], self.repo)

    def tearDown(self) -> None:
        self.temp_dir.cleanup()

    def pre_commit(self) -> subprocess.CompletedProcess[str]:
        environment = dict(os.environ)
        environment["PRE_COMMIT_DRY_RUN"] = "1"
        return subprocess.run(
            ["bash", "scripts/local/pre-commit-checks.sh"],
            cwd=self.repo,
            text=True,
            capture_output=True,
            env=environment,
        )

    def test_rejects_partial_staged_java(self) -> None:
        staged = self.java_file.read_text(encoding="utf-8") + "// staged\n"
        blob = subprocess.run(
            ["git", "hash-object", "-w", "--stdin"],
            cwd=self.repo,
            input=staged,
            text=True,
            capture_output=True,
            check=True,
        ).stdout.strip()
        run(
            ["git", "update-index", "--cacheinfo", f"100644,{blob},module/src/main/java/Example.java"],
            self.repo,
        )
        self.java_file.write_text(staged + "// unstaged\n", encoding="utf-8")

        result = self.pre_commit()

        self.assertEqual(1, result.returncode)
        self.assertIn("PRE_COMMIT_PARTIAL_STAGE", result.stdout)

    def test_counts_new_side_of_cross_module_rename(self) -> None:
        target = self.repo / "other/src/main/java/Renamed.java"
        target.parent.mkdir(parents=True)
        run(["git", "mv", "module/src/main/java/Example.java", "other/src/main/java/Renamed.java"], self.repo)
        run(["git", "add", "-A"], self.repo)

        result = self.pre_commit()

        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("java=1", result.stdout)

    def test_tolerates_deletion_without_java_content(self) -> None:
        run(["git", "rm", "-q", "module/src/main/java/Example.java"], self.repo)

        result = self.pre_commit()

        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("java=0", result.stdout)

    def test_accepts_fully_staged_java(self) -> None:
        self.java_file.write_text("class Example { int value; }\n", encoding="utf-8")
        run(["git", "add", "."], self.repo)

        result = self.pre_commit()

        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("java=1", result.stdout)

    def allow_only_gate(self, *codes: str) -> None:
        pattern = "|".join(codes)
        (self.repo / "scripts/lib/gate-result.sh").write_text(
            f'gate_run() {{ local code="$1"; shift 2; [[ "${{1:-}}" != --group ]] || shift 2; case "$code" in {pattern}) "$@" ;; esac; }}\n'
            'gate_skip() { :; }\n'
            'gate_section() { :; }\n'
            'gate_record_stat() { :; }\n'
            'gate_print_summary() { :; }\n'
            'gate_reset_collected() { :; }\n'
            'gate_assert_collected() { :; }\n'
            'gate_result() { :; }\n',
            encoding="utf-8",
        )

    def commit_fixture(self) -> str:
        run(["git", "add", "."], self.repo)
        run(["git", "commit", "-qm", "prepare fixture"], self.repo)
        return run(["git", "rev-parse", "HEAD"], self.repo).stdout.strip()

    def test_mapper_check_uses_index_in_linked_worktree(self) -> None:
        self.allow_only_gate("PRE_COMMIT_MAPPER_STATUS_WRITE")
        mapper = Path("module/src/main/resources/mapper/Shared.xml")
        (self.repo / mapper).parent.mkdir(parents=True)
        (self.repo / mapper).write_text("base\n", encoding="utf-8")
        wrapper = self.repo / "mvnw"
        wrapper.write_text(
            '#!/usr/bin/env bash\nset -eu\n'
            f'grep -qx staged "{mapper}"\n'
            'mkdir -p batch-test-support/target/surefire-reports\n'
            'printf \'<testsuite tests="1"/>\\n\' > batch-test-support/target/surefire-reports/'
            'TEST-io.github.pinpols.batch.common.arch.MapperStatusWriteConventionTest.xml\n',
            encoding="utf-8",
        )
        wrapper.chmod(0o755)
        self.commit_fixture()
        linked = self.repo / "linked"
        run(["git", "worktree", "add", "--detach", str(linked), "HEAD"], self.repo)
        worktrees_before = run(["git", "worktree", "list", "--porcelain"], self.repo).stdout
        environment = {**os.environ, "GIT_INDEX_FILE": run(
            ["git", "rev-parse", "--path-format=absolute", "--git-path", "index"], linked
        ).stdout.strip()}
        for staged, expected_status in (("staged\n", 0), ("rejected\n", 1)):
            with self.subTest(staged=staged):
                (linked / mapper).write_text(staged, encoding="utf-8")
                run(["git", "add", str(mapper)], linked)
                (linked / mapper).write_text("unstaged\n", encoding="utf-8")
                result = subprocess.run(
                    ["bash", "scripts/local/pre-commit-checks.sh"], cwd=linked, env=environment,
                    capture_output=True, text=True, check=False,
                )
                self.assertEqual(expected_status, result.returncode, result.stdout + result.stderr)
                self.assertEqual("unstaged\n", (linked / mapper).read_text(encoding="utf-8"))
                self.assertEqual(worktrees_before, run(["git", "worktree", "list", "--porcelain"], self.repo).stdout)

    def test_spotless_leaves_unstaged_java_outside_selection(self) -> None:
        self.allow_only_gate("PRE_COMMIT_SPOTLESS")
        staged = Path("module/src/main/java/with space,1/Selected.java")
        (self.repo / staged).parent.mkdir(parents=True)
        (self.repo / staged).write_text("class Selected {}\n", encoding="utf-8")
        wrapper = self.repo / "mvnw"
        wrapper.write_text(
            "#!/usr/bin/env python3\n"
            "from pathlib import Path\n"
            "import re, sys\n"
            "filters = next((a.split('=', 1)[1].split(',') for a in sys.argv "
            "if a.startswith('-DspotlessFiles=')), [])\n"
            "for file in Path('module').rglob('*.java'):\n"
            "    if not filters or any(re.fullmatch(p, str(file.resolve())) for p in filters):\n"
            "        file.write_text(file.read_text().replace('{}', ' {}').replace('  {}', ' {}'))\n",
            encoding="utf-8",
        )
        wrapper.chmod(0o755)
        self.commit_fixture()
        (self.repo / staged).write_text("class SelectedChanged{}\n", encoding="utf-8")
        self.java_file.write_text("class Example{}\n", encoding="utf-8")
        run(["git", "add", str(staged)], self.repo)
        result = run(["bash", "scripts/local/pre-commit-checks.sh"], self.repo, check=False)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual("class Example{}\n", self.java_file.read_text(encoding="utf-8"))
        self.assertEqual(
            "class SelectedChanged {}\n",
            run(["git", "show", f":{staged}"], self.repo).stdout,
        )

    def test_concurrent_push_checks_use_their_own_config_snapshots(self) -> None:
        self.allow_only_gate("PRE_PUSH_RUNTIME_CONFIG_BOUNDARIES", "PRE_PUSH_EMPTY_CHECKS")
        runner = self.repo / "scripts/local/pre-push-sdk-checks.sh"
        runner.write_bytes((ROOT / "scripts/local/pre-push-sdk-checks.sh").read_bytes())
        for name in (
            "check-java-control-flow", "check-infrastructure-abstraction-boundaries",
            "check-readiness-doc-sync", "check-direct-client-boundaries",
        ):
            (self.repo / f"scripts/ci/{name}.py").write_text("", encoding="utf-8")
        (self.repo / "scripts/ci/check-empty-checks.py").write_text(
            'print("独立快照静态检查已执行")\n', encoding="utf-8"
        )
        base = self.commit_fixture()
        linked = self.repo / "linked"
        run(["git", "worktree", "add", "--detach", str(linked), base], self.repo)
        java = self.java_file.with_name("NewProperties.java")
        java.write_text("@ConfigurationProperties class NewProperties {}\n", encoding="utf-8")
        run(["git", "add", str(java)], self.repo)
        run(["git", "commit", "-qm", "add config", "--", str(java)], self.repo)
        added = run(["git", "rev-parse", "HEAD"], self.repo).stdout.strip()
        run(["git", "rm", str(java)], self.repo)
        run(["git", "commit", "-qm", "delete config", "--", str(java)], self.repo)
        deleted = run(["git", "rev-parse", "HEAD"], self.repo).stdout.strip()
        guard = "scripts/ci/check-empty-checks.py"
        (self.repo / guard).write_text("raise SystemExit(1)\n", encoding="utf-8")
        run(["git", "commit", "-qm", "failing guard", "--", guard], self.repo)
        failed = run(["git", "rev-parse", "HEAD"], self.repo).stdout.strip()
        worktrees_before = run(["git", "worktree", "list", "--porcelain"], self.repo).stdout

        def push(pair: tuple[str, str]) -> subprocess.CompletedProcess[str]:
            baseline, head = pair
            return run(
                ["env", f"PRE_PUSH_HEAD={head}", f"PRE_PUSH_BASE={baseline}", "bash",
                 "scripts/local/pre-push-sdk-checks.sh", "--skip-build"],
                linked, check=False,
            )

        with ThreadPoolExecutor(max_workers=2) as executor:
            results = list(executor.map(push, [(base, added), (added, deleted)]))
        for result in results:
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertIn("独立快照静态检查已执行", result.stdout)
        # 检查失败后即使锁和临时工作树都清理成功，也必须保留失败退出码。
        rejected = push((deleted, failed))
        self.assertIn("EmptyChecks diff 门禁失败", rejected.stdout + rejected.stderr)
        self.assertEqual(1, rejected.returncode)
        self.assertEqual(worktrees_before, run(["git", "worktree", "list", "--porcelain"], self.repo).stdout)


if __name__ == "__main__":
    unittest.main()
