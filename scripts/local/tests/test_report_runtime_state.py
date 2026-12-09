# 用途：验证运行态报告的纯解析逻辑，避免依赖真实进程。
# 用法：在仓库根目录执行 python3 -m unittest scripts/local/tests/test_report_runtime_state.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "scripts/local/report-runtime-state.py"
SPEC = importlib.util.spec_from_file_location("report_runtime_state", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class ReportRuntimeStateTest(unittest.TestCase):
    def test_parse_start_epoch_accepts_ps_format(self) -> None:
        epoch = MODULE.parse_start_epoch("Mon Dec 09 03:38:43 2026")
        self.assertIsNotNone(epoch)
        self.assertGreater(epoch, 1_700_000_000)

    def test_parse_start_epoch_rejects_unknown_format(self) -> None:
        self.assertIsNone(MODULE.parse_start_epoch("not-a-date"))

    def test_manifest_info_reads_build_metadata(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            jar = Path(temp) / "app.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr(
                    "META-INF/MANIFEST.MF",
                    "Manifest-Version: 1.0\nImplementation-Version: 1.2.3\nBuild-SHA: abc123\n",
                )
            info = MODULE.manifest_info(jar, jar.stat().st_ino)
            self.assertEqual({}, MODULE.manifest_info(jar, jar.stat().st_ino + 1))
        self.assertEqual("1.2.3", info["Implementation-Version"])
        self.assertEqual("abc123", info["Build-SHA"])

    def test_application_jar_matches_launch_argument_instead_of_first_open_jar(self) -> None:
        opened = {"/tmp/agent.jar": 10, "/tmp/app dir/app.jar": 11}
        self.assertEqual(
            Path("/tmp/app dir/app.jar"),
            MODULE.application_jar('java -javaagent:/tmp/agent.jar -jar /tmp/app dir/app.jar --local', opened, None),
        )
        self.assertEqual(
            Path("/tmp/app dir/app.jar"),
            MODULE.application_jar('java -jar ./app.jar', opened, "/tmp/app dir"),
        )
        self.assertIsNone(MODULE.application_jar("java -jar /tmp/closed.jar", opened, None))

    def test_missing_frontend_is_reported_not_running(self) -> None:
        state = MODULE.frontend_state(Path("/tmp/does-not-exist-batch-console"))
        self.assertFalse(state["exists"])
        self.assertEqual([], state["processes"])

    def test_http_probe_reports_connection_error(self) -> None:
        row = MODULE.http_probe("http://127.0.0.1:1/actuator/health", timeout=0.2)
        self.assertIsNone(row["status"])
        self.assertIn("error", row)


if __name__ == "__main__":
    unittest.main()
