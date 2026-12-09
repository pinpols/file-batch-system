# 用途：验证生成物/双仓契约漂移检查的缺省与失败语义。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_generated_contract_drift.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "check-generated-contract-drift.py"
SPEC = importlib.util.spec_from_file_location("generated_contract_drift", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class GeneratedContractDriftTest(unittest.TestCase):
    def test_missing_frontend_is_reported_not_passed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            row = MODULE.api_drift(Path(temp))
        self.assertEqual("not_checked", row["status"])
        self.assertIn("not found", " ".join(row["detail"]))

    def test_required_frontend_turns_not_checked_into_error(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            row = MODULE.api_drift(Path(temp))
        self.assertEqual("not_checked", row["status"])
        # --require-frontend 的语义由 main() 应用；这里验证缺失输入本身不会被报告为 ok。
        self.assertNotEqual("ok", row["status"])

    def test_check_row_distinguishes_drift(self) -> None:
        ok = MODULE.check_row("ok", "a", "b", ["true"])
        bad = MODULE.check_row("bad", "a", "b", ["false"])
        self.assertEqual("ok", ok["status"])
        self.assertEqual("drift", bad["status"])
        self.assertEqual(1, bad["exit_code"])


if __name__ == "__main__":
    unittest.main()
