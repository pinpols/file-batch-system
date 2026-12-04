# 用途：验证 Key 字面量边界门禁的正反例。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_key_literals.py。
from __future__ import annotations

import importlib.util
import io
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-key-literals.py"
SPEC = importlib.util.spec_from_file_location("check_key_literals", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckKeyLiteralsTest(unittest.TestCase):
    def make_root(self, body: str) -> Path:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        source = root / "batch-console-api/src/main/java/Example.java"
        source.parent.mkdir(parents=True)
        source.write_text(f"class Example {{\n{body}\n}}\n", encoding="utf-8")
        return root

    def run_gate(self, root: Path) -> int:
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            return MODULE.main(["--root", str(root)])

    def test_clean_code_passes(self) -> None:
        root = self.make_root(
            '  String key = BatchRedisKeys.CONSOLE_REALTIME_CHANNEL;\n'
            '  String header = CommonConstants.DEFAULT_TENANT_ID_HEADER;'
        )
        self.assertEqual(self.run_gate(root), 0)

    def test_redis_literal_fails(self) -> None:
        self.assertEqual(self.run_gate(self.make_root('  String key = "batch:console:x";')), 1)

    def test_mdc_literal_fails(self) -> None:
        self.assertEqual(self.run_gate(self.make_root('  String tenant = MDC.get("tenant");')), 1)

    def test_header_literal_fails(self) -> None:
        self.assertEqual(self.run_gate(self.make_root('  String header = "Idempotency-Key";')), 1)

    def test_map_snake_case_outside_allowlist_fails(self) -> None:
        self.assertEqual(self.run_gate(self.make_root('  map.put("tenant_id", value);')), 1)


if __name__ == "__main__":
    unittest.main()
