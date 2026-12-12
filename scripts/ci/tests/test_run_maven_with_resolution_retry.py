# 用途：验证 Maven 重试包装只对依赖解析类瞬态失败重试，编译/测试失败立即失败。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_run_maven_with_resolution_retry。
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "run-maven-with-resolution-retry.sh"
HAS_TIMEOUT = shutil.which("gtimeout") or shutil.which("timeout")


class MavenResolutionRetryTest(unittest.TestCase):
    def run_wrapper(
        self,
        command: str,
        attempts: int = 3,
        maven_args: str | None = None,
        overrides: dict[str, str] | None = None,
    ) -> subprocess.CompletedProcess[str]:
        environment = dict(os.environ)
        environment.pop("MAVEN_ARGS", None)
        if maven_args is not None:
            environment["MAVEN_ARGS"] = maven_args
        environment["MAVEN_RESOLUTION_RETRY_ATTEMPTS"] = str(attempts)
        environment["MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS"] = "0"
        environment.pop("MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS", None)
        environment.pop("MAVEN_RESOLUTION_RETRY_JITTER_SECONDS", None)
        environment.update(overrides or {})
        return subprocess.run(
            ["bash", str(SCRIPT), "--", "bash", "-c", command],
            env=environment,
            text=True,
            capture_output=True,
            check=False,
        )

    def test_success_runs_once(self) -> None:
        result = self.run_wrapper("echo ok")

        self.assertEqual(0, result.returncode)
        self.assertIn("ok", result.stdout)

    def test_transient_resolution_failure_is_retried(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            marker = Path(workdir) / "attempt"
            command = (
                f"if [ ! -f {marker} ]; then touch {marker}; "
                "echo '[ERROR] Could not transfer artifact org.jacoco:jacoco-maven-plugin:pom:0.8.15, status code: 503'; "
                "exit 1; fi; echo second-ok"
            )
            result = self.run_wrapper(command)

        self.assertEqual(0, result.returncode)
        self.assertIn("second-ok", result.stdout)

    def test_maven_wrapper_download_failure_is_retried(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            marker = Path(workdir) / "attempt"
            command = (
                f"if [ ! -f {marker} ]; then touch {marker}; "
                "echo 'wget: Failed to fetch https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.10.0/apache-maven-3.10.0-bin.zip' >&2; "
                "exit 1; fi; echo wrapper-ok"
            )
            result = self.run_wrapper(command)

        self.assertEqual(0, result.returncode)
        self.assertIn("wrapper-ok", result.stdout)


    def test_fatal_parent_pom_resolution_failure_is_retried(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            marker = Path(workdir) / "attempt"
            command = (
                f"if [ ! -f {marker} ]; then touch {marker}; "
                "echo '[FATAL] Non-resolvable parent POM: Could not transfer artifact "
                "org.springframework.boot:spring-boot-starter-parent:pom:4.2.0 from/to central: "
                "status code: 429, reason phrase: Too Many Requests (429)'; "
                "exit 1; fi; echo fatal-retry-ok"
            )
            result = self.run_wrapper(command)

        self.assertEqual(0, result.returncode)
        self.assertIn("fatal-retry-ok", result.stdout)

    def test_business_failure_is_not_retried(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            counter = Path(workdir) / "attempts"
            command = f"echo x >> {counter}; echo 'Tests run: 1, Failures: 1'; exit 7"
            result = self.run_wrapper(command)
            attempts = len(counter.read_text(encoding="utf-8").splitlines())

        self.assertEqual(7, result.returncode)
        self.assertEqual(1, attempts)

    def test_retry_is_bounded(self) -> None:
        result = self.run_wrapper("echo '[ERROR] Could not transfer artifact x:y:pom:1: Read timed out'; exit 5", attempts=2)

        self.assertEqual(5, result.returncode)
        self.assertEqual(1, result.stderr.count("依赖解析类瞬态失败"))
        self.assertIn("放弃重试", result.stderr)

    def test_retry_does_not_start_when_backoff_exceeds_budget(self) -> None:
        result = self.run_wrapper(
            "echo '[ERROR] Could not transfer artifact x:y:pom:1: HTTP Status: 429'; exit 5",
            overrides={
                "MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS": "2",
                "MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS": "1",
            },
        )
        self.assertEqual(5, result.returncode)
        self.assertIn("TRANSIENT_RESOLUTION_EXHAUSTED", result.stderr)
        self.assertNotIn("后重试", result.stderr)

    @unittest.skipUnless(HAS_TIMEOUT, "requires GNU timeout")
    def test_retry_budget_limits_a_retry_that_does_not_finish(self) -> None:
        result = self.run_wrapper(
            'if [[ "${MAVEN_ARGS:-}" == *-U* ]]; then sleep 10; fi; '
            "echo '[ERROR] Could not transfer artifact x:y:pom:1: HTTP Status: 429'; exit 5",
            overrides={"MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS": "2"},
        )
        self.assertEqual(5, result.returncode)
        self.assertIn("TRANSIENT_RESOLUTION_EXHAUSTED", result.stderr)
        self.assertIn("retry_timeout", result.stderr)

    @unittest.skipUnless(HAS_TIMEOUT, "requires GNU timeout")
    def test_retry_budget_preserves_test_failure_after_recovery(self) -> None:
        result = self.run_wrapper(
            'if [[ "${MAVEN_ARGS:-}" == *-U* ]]; then '
            "echo '[ERROR] There are test failures'; exit 7; fi; "
            "echo '[ERROR] Could not transfer artifact x:y:pom:1: HTTP Status: 429'; exit 5",
            overrides={"MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS": "10"},
        )
        self.assertEqual(7, result.returncode)
        self.assertNotIn("TRANSIENT_RESOLUTION_EXHAUSTED", result.stderr)

    @unittest.skipUnless(HAS_TIMEOUT, "requires GNU timeout")
    def test_budgeted_backoff_doubles_between_attempts(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            sleep = Path(workdir) / "sleep"
            sleep.write_text('#!/bin/sh\nprintf "backoff=%s\\n" "$1"\n', encoding="utf-8")
            sleep.chmod(0o755)
            result = self.run_wrapper(
                "echo '[ERROR] Could not transfer artifact x:y:pom:1: HTTP Status: 429'; exit 5",
                attempts=4,
                overrides={
                    "PATH": os.pathsep.join((workdir, os.environ["PATH"])),
                    "MAVEN_RESOLUTION_RETRY_BUDGET_SECONDS": "30",
                    "MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS": "2",
                },
            )
        self.assertEqual(5, result.returncode)
        self.assertIn("reason=attempts", result.stderr)
        self.assertEqual(
            ["backoff=2", "backoff=4", "backoff=8"],
            [line for line in result.stdout.splitlines() if line.startswith("backoff=")],
        )

    def test_plain_missing_artifact_fails_without_retry(self) -> None:
        result = self.run_wrapper(
            "echo '[ERROR] Could not resolve dependencies: Could not find artifact x:y:jar:1'; exit 7"
        )

        self.assertEqual(7, result.returncode)
        self.assertNotIn("后重试", result.stderr)

    def test_test_output_with_network_error_fails_without_retry(self) -> None:
        result = self.run_wrapper(
            "echo '[ERROR] Could not transfer artifact x:y:jar:1: Connection reset'; "
            "echo '[ERROR] Failed to execute goal maven-surefire-plugin:3.5.4:test: There are test failures.'; exit 7"
        )

        self.assertEqual(7, result.returncode)
        self.assertNotIn("后重试", result.stderr)

    def test_retry_only_forces_refresh_after_initial_failure(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            counter = Path(workdir) / "attempts"
            result = self.run_wrapper(
                f'printf "%s\\n" "${{MAVEN_ARGS:-}}" >> {counter}; '
                'if [[ "${MAVEN_ARGS:-}" == *-U* ]]; then exit 0; fi; '
                "echo '[ERROR] Could not transfer artifact x:y:jar:1, status code: 429'; exit 3"
            )

            self.assertEqual(0, result.returncode)
            self.assertEqual(["", "-U"], counter.read_text(encoding="utf-8").splitlines())

    def test_retry_preserves_existing_maven_args_when_appending_refresh(self) -> None:
        with tempfile.TemporaryDirectory(prefix="mvn-retry-") as workdir:
            counter = Path(workdir) / "attempts"
            result = self.run_wrapper(
                f'printf "%s\\n" "${{MAVEN_ARGS:-}}" >> {counter}; '
                'if [[ "${MAVEN_ARGS:-}" == *-U* ]]; then exit 0; fi; '
                "echo '[ERROR] Could not transfer artifact x:y:jar:1, status code: 429'; exit 3",
                maven_args="-B -ntp",
            )

            self.assertEqual(0, result.returncode)
            self.assertEqual(
                ["-B -ntp", "-B -ntp -U"],
                counter.read_text(encoding="utf-8").splitlines(),
            )

    def test_invalid_attempt_count_cannot_skip_command_successfully(self) -> None:
        result = self.run_wrapper("echo must-not-run", attempts=0)

        self.assertEqual(2, result.returncode)
        self.assertNotIn("must-not-run", result.stdout)

    def test_usage_error(self) -> None:
        result = subprocess.run(
            ["bash", str(SCRIPT)], text=True, capture_output=True, check=False)

        self.assertEqual(2, result.returncode)
        self.assertIn("usage", result.stderr)


if __name__ == "__main__":
    unittest.main()
