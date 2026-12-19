#!/usr/bin/env python3
# 用途：验证 compose-release.sh 的分层顺序滚动、独立 Flyway 预迁移与优雅排空逻辑。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_compose_release.py。
"""验证 scripts/deploy/compose-release.sh 的分层顺序滚动、独立预迁移与优雅排空逻辑。"""

import http.server
import json
import os
import shutil
import stat
import subprocess
import tarfile
import tempfile
import threading
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
COMPOSE_RELEASE = ROOT / "scripts/deploy/compose-release.sh"
RELEASE_MANIFEST = ROOT / "scripts/deploy/release_manifest.py"
RELEASE_STATE = ROOT / "scripts/deploy/release_state.py"
PYTHON_RUNTIME = ROOT / "scripts/lib/python-runtime.sh"
COMPOSE_CD_WORKFLOW = ROOT / ".github/workflows/compose-cd.yml"
COMPOSE_CD_PROD_WORKFLOW = ROOT / ".github/workflows/compose-cd-production.yml"
COMPOSE_CD_ROLLBACK_WORKFLOW = ROOT / ".github/workflows/compose-cd-rollback.yml"
ORCHESTRATOR_DRAIN_CONTROLLER = (
    ROOT / "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/controller/OrchestratorDrainController.java"
)
ORCHESTRATOR_DRAIN_SERVICE = (
    ROOT / "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/OrchestratorDrainService.java"
)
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
        seen_calls: list[tuple[str, str]] = []

        class CoordinatedDrainHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, fmt: str, *args: object) -> None:
                return

            def do_POST(self) -> None:
                seen_calls.append(("POST", self.path))
                draining = self.path.endswith("/enable")
                body = json.dumps({"draining": draining, "inFlightLaunches": 0, "drained": draining}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self) -> None:
                seen_calls.append(("GET", self.path))
                body = json.dumps({"draining": True, "inFlightLaunches": 0, "drained": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), CoordinatedDrainHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with tempfile.TemporaryDirectory() as td:
                tmp = Path(td)
                log_file = tmp / "docker.log"
                env = self._base_env(tmp, log_file)
                env["BATCH_RELEASE_MODE"] = "COORDINATED"
                env["BATCH_RELEASE_ROLLOUT_ORDER"] = "worker-first"

                no_drain = subprocess.run(
                    ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "production"],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertNotEqual(no_drain.returncode, 0)
                self.assertIn("requires BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL", no_drain.stderr)

                shutil.rmtree(tmp / "state", ignore_errors=True)
                env["BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL"] = f"http://127.0.0.1:{server.server_port}"
                env["BATCH_RELEASE_DRAIN_TIMEOUT"] = "10"

                proc = subprocess.run(
                    ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "production"],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
                self.assertIn(("POST", "/internal/orchestrator/drain/enable"), seen_calls)
                self.assertIn(("GET", "/internal/orchestrator/drain/status"), seen_calls)
                self.assertIn(("POST", "/internal/orchestrator/drain/disable"), seen_calls)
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
        finally:
            server.shutdown()
            server.server_close()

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
                body = json.dumps({"draining": True, "inFlightLaunches": 0, "drained": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self) -> None:
                seen_methods.append(("GET", self.path, self.headers.get("X-Internal-Secret", "")))
                body = json.dumps({"draining": True, "inFlightLaunches": 0, "drained": True}).encode("utf-8")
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
                self.assertIn(("POST", "/internal/orchestrator/drain/enable", "test-secret"), seen_methods)
                self.assertIn(("GET", "/internal/orchestrator/drain/status", "test-secret"), seen_methods)
        finally:
            server.shutdown()
            server.server_close()

    def test_drain_contract_matches_controller_and_fails_closed_on_missing_fields(self) -> None:
        controller_src = ORCHESTRATOR_DRAIN_CONTROLLER.read_text(encoding="utf-8")
        service_src = ORCHESTRATOR_DRAIN_SERVICE.read_text(encoding="utf-8")
        script_src = COMPOSE_RELEASE.read_text(encoding="utf-8")

        self.assertIn('@RequestMapping("/internal/orchestrator/drain")', controller_src)
        self.assertIn('@PostMapping("/enable")', controller_src)
        self.assertIn('@GetMapping("/status")', controller_src)
        self.assertIn('@PostMapping("/disable")', controller_src)
        self.assertIn("int inFlightLaunches", service_src)
        self.assertIn("boolean drained", service_src)
        self.assertIn("${drain_base}/enable", script_src)
        self.assertIn("${drain_base}/status", script_src)
        self.assertIn("/internal/orchestrator/drain/disable", script_src)

        class MissingFieldsHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, fmt: str, *args: object) -> None:
                return

            def do_POST(self) -> None:
                body = json.dumps({"draining": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self) -> None:
                body = json.dumps({"draining": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), MissingFieldsHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            with tempfile.TemporaryDirectory() as td:
                tmp = Path(td)
                log_file = tmp / "docker.log"
                env = self._base_env(tmp, log_file)
                env["BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL"] = f"http://127.0.0.1:{server.server_port}"
                env["BATCH_RELEASE_DRAIN_TIMEOUT"] = "4"

                proc = subprocess.run(
                    ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "staging"],
                    env=env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertNotEqual(proc.returncode, 0)
                self.assertIn("missing required fields", proc.stderr)
        finally:
            server.shutdown()
            server.server_close()

    def test_canary_mode_refuses_automatic_full_promotion_without_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)
            env["BATCH_RELEASE_MODE"] = "CANARY"

            proc = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(SAMPLE_MANIFEST), "staging"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("CANARY mode refuses automatic full promotion", proc.stderr)
            lines = log_file.read_text(encoding="utf-8").splitlines() if log_file.exists() else []
            self.assertFalse(any(" up -d " in line for line in lines), msg=f"unexpected rollout: {lines}")
            state = json.loads((tmp / "state/staging/release-state.json").read_text(encoding="utf-8"))
            self.assertEqual(state["state"], "PAUSED")
            self.assertEqual(state["failedStage"], "VERIFYING")

    def test_rollback_after_completed_deploy_transitions_state_and_checks_expected_release(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)

            manifest_v1 = tmp / "manifest-v1.json"
            manifest_v2 = tmp / "manifest-v2.json"
            base = json.loads(SAMPLE_MANIFEST.read_text(encoding="utf-8"))
            m1 = dict(base, releaseId="cd-v1-aaaaaaaaaaaa")
            m2 = dict(base, releaseId="cd-v2-bbbbbbbbbbbb")
            manifest_v1.write_text(json.dumps(m1), encoding="utf-8")
            manifest_v2.write_text(json.dumps(m2), encoding="utf-8")

            p1 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v1), "production"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(p1.returncode, 0, msg=p1.stdout + p1.stderr)
            p2 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v2), "production"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(p2.returncode, 0, msg=p2.stdout + p2.stderr)

            mismatch_env = dict(env, BATCH_RELEASE_EXPECTED_CURRENT_RELEASE_ID="cd-other-00000000")
            bad_rb = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "rollback", "production"],
                env=mismatch_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(bad_rb.returncode, 0)
            self.assertIn("does not match expected", bad_rb.stderr)

            ok_env = dict(env, BATCH_RELEASE_EXPECTED_CURRENT_RELEASE_ID="cd-v2-bbbbbbbbbbbb")
            rb = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "rollback", "production"],
                env=ok_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(rb.returncode, 0, msg=rb.stdout + rb.stderr)
            state = json.loads((tmp / "state/production/release-state.json").read_text(encoding="utf-8"))
            self.assertEqual(state["state"], "ROLLED_BACK")
            self.assertEqual(state["releaseId"], "cd-v1-aaaaaaaaaaaa")
            self.assertEqual(state["rollbackFromReleaseId"], "cd-v2-bbbbbbbbbbbb")
            self.assertEqual(state["rollbackToReleaseId"], "cd-v1-aaaaaaaaaaaa")
            self.assertEqual(state["rollbackStatus"], "SUCCEEDED")

    def test_workflows_share_environment_concurrency_group(self) -> None:
        staging_wf = COMPOSE_CD_WORKFLOW.read_text(encoding="utf-8")
        prod_wf = COMPOSE_CD_PROD_WORKFLOW.read_text(encoding="utf-8")
        rollback_wf = COMPOSE_CD_ROLLBACK_WORKFLOW.read_text(encoding="utf-8")

        self.assertIn("group: compose-cd-env-staging", staging_wf)
        self.assertIn("group: compose-cd-env-production", prod_wf)
        self.assertIn("group: compose-cd-env-${{ inputs.target_environment }}", rollback_wf)
        self.assertIn("BATCH_RELEASE_EXPECTED_CURRENT_RELEASE_ID='$RELEASE_ID'", prod_wf)

    def test_release_bundle_unpack_contains_state_tool_and_consistent_digests(self) -> None:
        staging_workflow = COMPOSE_CD_WORKFLOW.read_text(encoding="utf-8")
        prod_workflow = COMPOSE_CD_PROD_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("scripts/deploy/release_state.py", staging_workflow)
        self.assertIn("tar -xzf release/platform-release.tar.gz -C release/extracted", prod_workflow)
        self.assertNotIn("[[ -f release/release-manifest.json && -f release/platform-release.tar.gz ]]", prod_workflow)

        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            bundle_dir = tmp / "bundle"
            (bundle_dir / "backend/scripts/deploy").mkdir(parents=True)
            (bundle_dir / "backend/scripts/lib").mkdir(parents=True)
            (bundle_dir / "backend/deploy/docker/compose").mkdir(parents=True)
            (bundle_dir / "frontend").mkdir(parents=True)

            shutil.copy2(SAMPLE_MANIFEST, bundle_dir / "release-manifest.json")
            for script in (COMPOSE_RELEASE, RELEASE_MANIFEST, RELEASE_STATE):
                shutil.copy2(script, bundle_dir / "backend/scripts/deploy" / script.name)
            shutil.copy2(PYTHON_RUNTIME, bundle_dir / "backend/scripts/lib/python-runtime.sh")
            for compose_name in ("app.yml", "app.deploy.yml", "app.external.deploy.yml"):
                shutil.copy2(
                    ROOT / "deploy/docker/compose" / compose_name,
                    bundle_dir / "backend/deploy/docker/compose" / compose_name,
                )
            (bundle_dir / "frontend/docker-compose.yml").write_text("services: {}\n", encoding="utf-8")
            (bundle_dir / "frontend/docker-compose.deploy.yml").write_text("services: {}\n", encoding="utf-8")

            archive = tmp / "platform-release.tar.gz"
            with tarfile.open(archive, "w:gz") as tf:
                tf.add(bundle_dir, arcname=".")

            staging_unpack = tmp / "staging-unpack"
            prod_unpack = tmp / "prod-unpack"
            for dest in (staging_unpack, prod_unpack):
                dest.mkdir()
                with tarfile.open(archive, "r:gz") as tf:
                    tf.extractall(dest, filter="data")

            staging_manifest = json.loads((staging_unpack / "release-manifest.json").read_text(encoding="utf-8"))
            prod_manifest = json.loads((prod_unpack / "release-manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(staging_manifest["images"], prod_manifest["images"])
            self.assertTrue((prod_unpack / "backend/scripts/deploy/release_state.py").is_file())

            validate_proc = subprocess.run(
                ["python3", str(prod_unpack / "backend/scripts/deploy/release_manifest.py"), "validate", str(prod_unpack / "release-manifest.json")],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(validate_proc.returncode, 0, msg=validate_proc.stdout + validate_proc.stderr)

            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)
            env["BATCH_RELEASE_FRONTEND_COMPOSE_FILE"] = str(prod_unpack / "frontend/docker-compose.yml")
            env["BATCH_RELEASE_FRONTEND_DEPLOY_COMPOSE_FILE"] = str(prod_unpack / "frontend/docker-compose.deploy.yml")

            deploy_proc = subprocess.run(
                [
                    "bash",
                    str(prod_unpack / "backend/scripts/deploy/compose-release.sh"),
                    "deploy",
                    str(prod_unpack / "release-manifest.json"),
                    "production",
                ],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(deploy_proc.returncode, 0, msg=deploy_proc.stdout + deploy_proc.stderr)
            state = json.loads((tmp / "state/production/release-state.json").read_text(encoding="utf-8"))
            self.assertEqual(state["releaseId"], staging_manifest["releaseId"])

    def test_canary_missing_evidence_with_existing_previous_pauses_without_rollback_or_recovery(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)

            base = json.loads(SAMPLE_MANIFEST.read_text(encoding="utf-8"))
            manifest_v1 = tmp / "manifest-v1.json"
            manifest_v2 = tmp / "manifest-v2.json"
            manifest_v1.write_text(json.dumps(dict(base, releaseId="cd-v1-aaaaaaaaaaaa")), encoding="utf-8")
            manifest_v2.write_text(json.dumps(dict(base, releaseId="cd-v2-bbbbbbbbbbbb")), encoding="utf-8")

            p1 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v1), "staging"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(p1.returncode, 0, msg=p1.stdout + p1.stderr)
            log_file.write_text("", encoding="utf-8")

            canary_env = dict(
                env,
                BATCH_RELEASE_MODE="CANARY",
                BATCH_RELEASE_ALLOW_AUTO_ROLLBACK="1",
                BATCH_RELEASE_PRE_MIGRATE="1",
                BATCH_RELEASE_DRAIN_ORCHESTRATOR_URL="http://127.0.0.1:1",
            )
            p2 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v2), "staging"],
                env=canary_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(p2.returncode, 0)
            self.assertIn("CANARY mode refuses automatic full promotion", p2.stderr)

            lines = log_file.read_text(encoding="utf-8").splitlines() if log_file.exists() else []
            self.assertFalse(any(" run --rm " in line for line in lines), msg=f"unexpected pre-migration: {lines}")
            self.assertFalse(any(" up -d " in line for line in lines), msg=f"unexpected rollout: {lines}")
            state = json.loads((tmp / "state/staging/release-state.json").read_text(encoding="utf-8"))
            self.assertEqual(state["state"], "PAUSED")
            self.assertEqual(state["failedStage"], "VERIFYING")
            states_seen = [entry["to"] for entry in state["history"]]
            self.assertNotIn("MIGRATING", states_seen)
            self.assertNotIn("ROLLING_BACK", states_seen)
            self.assertNotIn("RECOVERY_REQUIRED", states_seen)
            stable = json.loads((tmp / "state/staging/stable.json").read_text(encoding="utf-8"))
            self.assertEqual(stable["releaseId"], "cd-v1-aaaaaaaaaaaa")

    def test_auto_rollback_success_records_restored_previous_release_id(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            log_file = tmp / "docker.log"
            env = self._base_env(tmp, log_file)

            base = json.loads(SAMPLE_MANIFEST.read_text(encoding="utf-8"))
            manifest_v1 = tmp / "manifest-v1.json"
            manifest_v2 = tmp / "manifest-v2.json"
            manifest_v1.write_text(json.dumps(dict(base, releaseId="cd-v1-aaaaaaaaaaaa")), encoding="utf-8")
            manifest_v2.write_text(json.dumps(dict(base, releaseId="cd-v2-bbbbbbbbbbbb")), encoding="utf-8")

            p1 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v1), "staging"],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(p1.returncode, 0, msg=p1.stdout + p1.stderr)

            # 仅让 v2 首次 postcheck 健康探针失败，触发自动回滚到 v1；回滚验证放行
            fail_once_flag = tmp / "fail-v2-once"
            fail_once_flag.write_text("1", encoding="utf-8")
            curl_stub = Path(env["PATH"].split(":")[0]) / "curl"
            curl_stub.write_text(
                f"""#!/usr/bin/env bash
if [[ -f "{fail_once_flag}" ]]; then
  sleep 1.2
  rm -f "{fail_once_flag}"
  exit 22
fi
exit 0
""",
                encoding="utf-8",
            )
            curl_stub.chmod(0o755)

            rb_env = dict(
                env,
                BATCH_RELEASE_ALLOW_AUTO_ROLLBACK="1",
                BATCH_RELEASE_HEALTH_TIMEOUT="1",
                BATCH_RELEASE_HEALTH_URLS="http://127.0.0.1:18080/actuator/health",
            )
            p2 = subprocess.run(
                ["bash", str(COMPOSE_RELEASE), "deploy", str(manifest_v2), "staging"],
                env=rb_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(p2.returncode, 0)
            state = json.loads((tmp / "state/staging/release-state.json").read_text(encoding="utf-8"))
            self.assertEqual(state["state"], "ROLLED_BACK")
            self.assertEqual(state["releaseId"], "cd-v1-aaaaaaaaaaaa")
            self.assertEqual(state["rollbackFromReleaseId"], "cd-v2-bbbbbbbbbbbb")
            self.assertEqual(state["rollbackToReleaseId"], "cd-v1-aaaaaaaaaaaa")
            self.assertEqual(state["rollbackStatus"], "SUCCEEDED")
            stable = json.loads((tmp / "state/staging/stable.json").read_text(encoding="utf-8"))
            self.assertEqual(stable["releaseId"], "cd-v1-aaaaaaaaaaaa")


if __name__ == "__main__":
    unittest.main()
