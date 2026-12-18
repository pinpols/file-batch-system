#!/usr/bin/env python3
# 用途：验证 compose-release.sh 的分层顺序滚动、独立 Flyway 预迁移与优雅排空逻辑。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_compose_release.py。
"""验证 scripts/deploy/compose-release.sh 的分层顺序滚动、独立预迁移与优雅排空逻辑。"""

import http.server
import json
import os
import stat
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
COMPOSE_RELEASE = ROOT / "scripts/deploy/compose-release.sh"
SAMPLE_MANIFEST = ROOT / "deploy/release/release-manifest.example.json"


def _make_fake_docker(bin_dir: Path, log_file: Path, manifest_path: Path) -> None:
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    images_json = json.dumps(manifest["images"])
    docker_bin = bin_dir / "docker"
    docker_bin.write_text(
        f"""#!/usr/bin/env python3
import json
import pathlib
import sys

log_file = pathlib.Path({str(log_file)!r})
images = json.loads({images_json!r})
args = sys.argv[1:]
with log_file.open("a", encoding="utf-8") as fh:
    fh.write(" ".join(args) + "\\n")

if args[:1] == ["compose"]:
    if "ps" in args and "-q" in args:
        svc = args[-1]
        print(f"cid-{{svc}}")
        sys.exit(0)
    sys.exit(0)

if args[:1] == ["inspect"]:
    fmt = args[2]
    cid = args[-1]
    svc = cid.removeprefix("cid-")
    if "Config.Image" in fmt:
        print(images[svc])
    elif "State.Status" in fmt:
        print("running")
    elif "State.Health" in fmt:
        print("healthy")
    sys.exit(0)

sys.exit(0)
""",
        encoding="utf-8",
    )
    docker_bin.chmod(docker_bin.stat().st_mode | stat.S_IXUSR)


class ComposeReleaseStagedRolloutTest(unittest.TestCase):
    def _base_env(self, tmp: Path, log_file: Path) -> dict[str, str]:
        bin_dir = tmp / "bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        _make_fake_docker(bin_dir, log_file, SAMPLE_MANIFEST)

        env_file = tmp / ".env.release"
        env_file.write_text("POSTGRES_PASSWORD=test\n", encoding="utf-8")
        fe_compose = tmp / "fe-compose.yml"
        fe_compose.write_text("services: {}\n", encoding="utf-8")
        fe_deploy = tmp / "fe-deploy.yml"
        fe_deploy.write_text("services: {}\n", encoding="utf-8")

        env = os.environ.copy()
        env["PATH"] = f"{bin_dir}:{env['PATH']}"
        env["BATCH_RELEASE_ENV_FILE"] = str(env_file)
        env["BATCH_RELEASE_FRONTEND_COMPOSE_FILE"] = str(fe_compose)
        env["BATCH_RELEASE_FRONTEND_DEPLOY_COMPOSE_FILE"] = str(fe_deploy)
        env["BATCH_RELEASE_STATE_DIR"] = str(tmp / "state")
        env["BATCH_RELEASE_HEALTH_TIMEOUT"] = "15"
        return env

    def test_staged_rollout_order_and_pre_migrate(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)
            env["BATCH_RELEASE_PRE_MIGRATE"] = "1"
            env["BATCH_RELEASE_STAGED_ROLLOUT"] = "1"

            proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "staging"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
            lines = log_file.read_text(encoding="utf-8").splitlines()

            run_lines = [line for line in lines if " run --rm --no-deps " in line]
            self.assertEqual(len(run_lines), 1)
            self.assertIn("SPRING_FLYWAY_ENABLED=true", run_lines[0])
            self.assertIn("lock_timeout=5s", run_lines[0])
            self.assertIn("statement_timeout=60s", run_lines[0])
            self.assertTrue(run_lines[0].endswith("orchestrator"))

            up_lines = [line for line in lines if " up -d --no-build " in line]
            self.assertEqual(len(up_lines), 3)
            self.assertTrue(up_lines[0].endswith("orchestrator trigger"))
            self.assertTrue(
                up_lines[1].endswith(
                    "worker-import worker-export worker-process worker-dispatch worker-atomic"
                )
            )
            self.assertTrue(up_lines[2].endswith("console-api frontend"))

            state_file = tmp / "state/staging/release-state.json"
            state = json.loads(state_file.read_text(encoding="utf-8"))
            self.assertEqual(state["state"], "COMPLETED")
            self.assertEqual(state["mode"], "STANDARD")
            self.assertEqual(state["rolloutOrder"], "control-first")

    def test_worker_first_and_coordinated_mode_transitions(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)
            env["BATCH_RELEASE_MODE"] = "COORDINATED"
            env["BATCH_RELEASE_ROLLOUT_ORDER"] = "worker-first"

            proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "production"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
            lines = log_file.read_text(encoding="utf-8").splitlines()
            up_lines = [line for line in lines if " up -d --no-build " in line]
            self.assertEqual(len(up_lines), 3)
            self.assertTrue(
                up_lines[0].endswith(
                    "worker-import worker-export worker-process worker-dispatch worker-atomic"
                )
            )
            self.assertTrue(up_lines[1].endswith("orchestrator trigger"))
            self.assertTrue(up_lines[2].endswith("console-api frontend"))

            status_proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "status", "production"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(status_proc.returncode, 0, msg=status_proc.stderr)
            state = json.loads(status_proc.stdout)
            self.assertEqual(state["state"], "COMPLETED")
            visited = [entry["to"] for entry in state["history"]]
            self.assertEqual(
                visited,
                [
                    "CREATED",
                    "PRECHECK",
                    "QUIESCING",
                    "DRAINING",
                    "PROMOTING",
                    "POSTCHECK",
                    "RESUMING",
                    "COMPLETED",
                ],
            )

    def test_lock_conflict_rejects_concurrent_deploy(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)
            lock_dir = tmp / "state/staging/.deploy-lock"
            lock_dir.mkdir(parents=True, exist_ok=True)

            proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "staging"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 3)
            self.assertIn("another release operation holds", proc.stderr)

    def test_migrate_subcommand_invokes_orchestrator_oneshot(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)

            proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "migrate", str(SAMPLE_MANIFEST), "production"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
            lines = log_file.read_text(encoding="utf-8").splitlines()
            self.assertTrue(any(" pull orchestrator" in line for line in lines))
            self.assertTrue(
                any(
                    " run --rm --no-deps " in line
                    and "SPRING_MAIN_WEB_APPLICATION_TYPE=none" in line
                    and line.endswith("orchestrator")
                    for line in lines
                )
            )

    def test_drain_hook_calls_orchestrator_drain_endpoint(self) -> None:
        seen_methods: list[tuple[str, str, str]] = []

        class DrainHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, fmt: str, *args: object) -> None:
                return

            def do_POST(self) -> None:
                seen_methods.append(("POST", self.path, self.headers.get("X-Internal-Secret", "")))
                body = json.dumps({"draining": True, "inFlightLaunches": 0}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self) -> None:
                seen_methods.append(("GET", self.path, self.headers.get("X-Internal-Secret", "")))
                body = json.dumps({"draining": True, "inFlightLaunches": 0}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), DrainHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with tempfile.TemporaryDirectory() as td:
                tmp = Path(td)
                log_file = tmp / "docker.log"
                env = self._base_env(tmp, log_file)
                env["BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL"] = f"http://127.0.0.1:{server.server_port}"
                env["BATCH_RELEASE_INTERNAL_SECRET"] = "test-secret"
                env["BATCH_RELEASE_DRAIN_TIMEOUT"] = "10"

                proc = subprocess.run(
                    ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "staging"],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
                self.assertIn(("POST", "/internal/orchestrator/drain", "test-secret"), seen_methods)
                self.assertIn(("GET", "/internal/orchestrator/drain", "test-secret"), seen_methods)
        finally:
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    unittest.main()
