# 用途：验证 API 字段 camelCase 门禁的正反例。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_api_field_naming.py。
from __future__ import annotations

import importlib.util
import io
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-api-field-naming.py"
SPEC = importlib.util.spec_from_file_location("check_api_field_naming", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckApiFieldNamingTest(unittest.TestCase):
    def make_root(self, *, snake: bool) -> Path:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        (root / "docs/api").mkdir(parents=True)
        for relative in MODULE.SPEC_PATHS:
            document = (
                "components:\n"
                "  schemas:\n"
                "    Example:\n"
                "      type: object\n"
                "      properties:\n"
                f"        {'bad_key' if snake else 'goodKey'}:\n"
                "          type: string\n"
            )
            (root / relative).write_text(document, encoding="utf-8")
        for relative in MODULE.JAVA_ROOTS:
            source = root / relative / "Example.java"
            source.parent.mkdir(parents=True)
            annotation = '@JsonProperty("bad_key")' if snake else ""
            source.write_text(
                "class Example {\n"
                f"  {annotation}\n"
                "  private String value;\n"
                "}\n",
                encoding="utf-8",
            )
        return root

    def test_clean_tree_passes(self) -> None:
        root = self.make_root(snake=False)
        with redirect_stdout(io.StringIO()):
            self.assertEqual(MODULE.main(["--root", str(root)]), 0)

    def test_snake_case_schema_fails(self) -> None:
        root = self.make_root(snake=True)
        with redirect_stderr(io.StringIO()) as stderr:
            self.assertEqual(MODULE.main(["--root", str(root)]), 1)
        output = stderr.getvalue()
        self.assertIn("bad_key", output)
        self.assertIn("@JsonProperty", output)

    def test_missing_spec_is_environment_error(self) -> None:
        root = self.make_root(snake=False)
        (root / MODULE.SPEC_PATHS[0]).unlink()
        with redirect_stderr(io.StringIO()):
            self.assertEqual(MODULE.main(["--root", str(root)]), 2)


if __name__ == "__main__":
    unittest.main()
