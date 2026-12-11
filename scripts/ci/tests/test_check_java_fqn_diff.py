#!/usr/bin/env python3
# 用途：验证新增 Java 全限定类型名检查的代码、字符串与 diff 解析边界。
# 用法：python3 -m unittest scripts/ci/tests/test_check_java_fqn_diff.py。
import importlib.util
from pathlib import Path
import unittest

path = Path(__file__).resolve().parents[1] / 'check-java-fqn-diff.py'
spec = importlib.util.spec_from_file_location('check_java_fqn_diff', path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class FqnDiffTest(unittest.TestCase):
    def test_code_type_is_rejected_and_annotation_string_is_allowed(self):
        source = '@ResourceLock("java.util.Locale.default")\njava.util.List<String> values;\n'
        lines = ['Example.java:1:' + source.splitlines()[0], 'Example.java:2:' + source.splitlines()[1]]
        self.assertEqual(module.findings(lines, lambda _: source), [lines[1]])

    def test_comments_text_blocks_and_imports_are_ignored(self):
        source = 'import java.util.List;\nString x = """\njava.util.List text\n""";\n// java.util.List\n'
        lines = [f'Example.java:{i}:{line}' for i, line in enumerate(source.splitlines(), 1)]
        self.assertEqual(module.findings(lines, lambda _: source), [])

    def test_parse_added_java_lines_extracts_java_additions_only(self):
        diff_text = '\n'.join([
            'diff --git a/Foo.java b/Foo.java',
            '--- a/Foo.java',
            '+++ b/Foo.java',
            '@@ -10,0 +11,2 @@',
            '+java.util.List<String> items;',
            '+// comment',
            'diff --git a/README.md b/README.md',
            '--- a/README.md',
            '+++ b/README.md',
            '@@ -1,0 +2,1 @@',
            '+java.util.List',
        ])
        self.assertEqual(
            module.parse_added_java_lines(diff_text),
            ['Foo.java:11:java.util.List<String> items;', 'Foo.java:12:// comment'],
        )


if __name__ == '__main__':
    unittest.main()
