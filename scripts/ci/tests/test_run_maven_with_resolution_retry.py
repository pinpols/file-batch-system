# 用途：验证 Maven 重试包装只对依赖解析类瞬态失败重试，编译/测试失败立即失败。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_run_maven_with_resolution_retry。
import os
import subprocess
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "run-maven-with-resolution-retry.sh"


class MavenResolutionRetryTest(unittest.TestCase):
    def run_wrapper(
        self, command: str, attempts: int = 3, maven_args: str | None = None
    ) -> subprocess.CompletedProcess[str]:
        environment = dict(os.environ)
        environment.pop("MAVEN_ARGS", None)
        if maven_args is not None:
            environment["MAVEN_ARGS"] = maven_args
        environment["MAVEN_RESOLUTION_RETRY_ATTEMPTS"] = str(attempts)
        environment["MAVEN_RESOLUTION_RETRY_BACKOFF_SECONDS"] = "0"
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
