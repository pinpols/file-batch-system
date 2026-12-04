#!/usr/bin/env python3
# 用途：验证合并后的 Shell Bash 3.2 / Linux 可移植性门禁。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_shell_portability.py。
from __future__ import annotations

import contextlib
import importlib.util
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).parents[1] / "check-shell-portability.py"
SPEC = importlib.util.spec_from_file_location("shell_portability", SCRIPT)
assert SPEC and SPEC.loader
CHECKER = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = CHECKER
SPEC.loader.exec_module(CHECKER)


class ShellPortabilityTest(unittest.TestCase):
    def scan(self, content: str) -> str:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            script = root / "probe.sh"
            script.write_text(content, encoding="utf-8")
            with patch.object(CHECKER, "ROOT", root):
                return "\n".join(CHECKER.scan_file(script))

    def test_bash32_syntax_is_rejected(self):
        self.assertIn("lowercase-expansion", self.scan('echo "${value,,}"\n'))
        self.assertIn("uppercase-expansion", self.scan('echo "${value^^}"\n'))
        self.assertIn("mapfile", self.scan("mapfile -t rows < <(printf 'a\\n')\n"))
        self.assertIn("readarray", self.scan("readarray -t rows < <(printf 'a\\n')\n"))
        self.assertIn("associative-array", self.scan("declare -A lookup=()\n"))
        self.assertIn("variable-test", self.scan("if [[ -v FLAG ]]; then :; fi\n"))
        self.assertEqual(self.scan('if [[ -n "${FLAG+x}" ]]; then :; fi\n'), "")

    def test_bash32_exemption_does_not_hide_linux_rules(self):
        content = "#!/usr/bin/env bash\n# shell-min-version: 4\ndeclare -A lookup=()\ndate -v+1d\n"
        output = self.scan(content)
        self.assertNotIn("associative-array", output)
        self.assertIn("bsd-date-v", output)

    def test_linux_only_tools_are_rejected(self):
        self.assertIn("bsd-date-v", self.scan("date -v+1d\n"))
        self.assertIn("bsd-sed-in-place", self.scan("sed -i '' 's/a/b/' f\n"))
        self.assertIn("pbcopy-pbpaste", self.scan("pbcopy\n"))
        self.assertIn("gnu-xargs-r", self.scan("printf '%s\\n' \"$@\" | xargs -r rm -f\n"))

    def test_portable_fallbacks_are_allowed(self):
        self.assertEqual(self.scan("stat -f %z data || stat -c %s data\n"), "")
        self.assertEqual(
            self.scan(
                "if command -v sha256sum >/dev/null 2>&1; then\n"
                "  sha256sum data\n"
                "else\n"
                "  shasum -a 256 data\n"
                "fi\n"
            ),
            "",
        )

    def test_explicit_hook_candidate_is_scanned(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            hooks = root / ".githooks"
            hooks.mkdir()
            hook = hooks / "pre-commit"
            hook.write_text('echo "${value,,}"\n', encoding="utf-8")
            with patch.object(CHECKER, "ROOT", root):
                self.assertEqual(CHECKER.tracked_shell_files([".githooks/pre-commit"]), [hook])
                self.assertIn("lowercase-expansion", "\n".join(CHECKER.scan_file(hook)))

    def test_git_hooks_are_scanned(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            hooks = root / ".githooks"
            hooks.mkdir()
            hook = hooks / "pre-commit"
            hook.write_text('echo "${value,,}"\n', encoding="utf-8")
            listing = subprocess.CompletedProcess(args=[], returncode=0, stdout="")
            with patch.object(CHECKER, "ROOT", root), patch.object(
                CHECKER.subprocess, "run", return_value=listing
            ):
                self.assertEqual(CHECKER.tracked_shell_files(), [hook])
                self.assertIn("lowercase-expansion", "\n".join(CHECKER.scan_file(hook)))

    def test_default_inventory_omits_deleted_and_retains_untracked_scripts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tracked = root / "tracked.sh"
            untracked = root / "untracked.sh"
            tracked.write_text("#!/usr/bin/env bash\n", encoding="utf-8")
            untracked.write_text("#!/usr/bin/env bash\n", encoding="utf-8")
            listing = subprocess.CompletedProcess(
                args=[], returncode=0, stdout="deleted.sh\ntracked.sh\nuntracked.sh\n"
            )
            with patch.object(CHECKER, "ROOT", root), patch.object(
                CHECKER.subprocess, "run", return_value=listing
            ) as git:
                self.assertEqual(CHECKER.tracked_shell_files(), [tracked, untracked])
                self.assertIn("--others", git.call_args.args[0])

    def test_failure_propagates_from_untracked_script(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "untracked.sh").write_text("date -v+1d\n", encoding="utf-8")
            listing = subprocess.CompletedProcess(
                args=[], returncode=0, stdout="deleted.sh\nuntracked.sh\n"
            )
            output = io.StringIO()
            with patch.object(CHECKER, "ROOT", root), patch.object(
                CHECKER.subprocess, "run", return_value=listing
            ), contextlib.redirect_stdout(output):
                self.assertEqual(CHECKER.main([]), 1)
            self.assertIn("untracked.sh:1: bsd-date-v", output.getvalue())


if __name__ == "__main__":
    unittest.main()
