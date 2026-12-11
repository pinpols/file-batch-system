#!/usr/bin/env python3
# 用途：识别差异新增代码中的 Java 全限定类型名，排除注释和字面量。
# 用法：python3 scripts/ci/check-java-fqn-diff.py <新增行清单> | --staged | --base-ref <基线引用>。
"""复用 Java 掩码规则识别新增代码中的全限定类型名。"""
import argparse
import re
import runpy
import subprocess
import sys
from pathlib import Path

MASK_JAVA = runpy.run_path(str(Path(__file__).with_name('check-test-conventions.py')))['mask_java']
FQN = re.compile(r'\bjava\.(?:util|net|io|time|nio|lang)\.[A-Z][a-zA-Z0-9_]+')
HUNK_RE = re.compile(r'^@@ -\d+(?:,\d+)? \+(\d+)(?:,\d+)? @@')


def findings(diff_lines, read_source):
    """在完整源文件掩码上核验差异行，保留原始内容用于诊断。"""
    cache = {}
    found = []
    for raw in diff_lines:
        if not FQN.search(raw):
            continue
        path, number, _ = raw.split(':', 2)
        if path not in cache:
            cache[path] = MASK_JAVA(read_source(path)).splitlines()
        index = int(number) - 1
        if index < 0 or index >= len(cache[path]):
            raise ValueError(f'差异行不在源文件内：{path}:{number}')
        source = cache[path][index]
        if re.match(r'\s*(?:import|package)\b', source):
            continue
        if FQN.search(source):
            found.append(raw)
    return found


def parse_added_java_lines(diff_text):
    """从 git diff -U0 输出中提取新增 Java 代码行（path:lineno:content）。"""
    result = []
    current_path = None
    line_no = 0
    for line in diff_text.splitlines():
        if line.startswith('+++ b/'):
            current_path = line[6:]
            continue
        if line.startswith('+++ /dev/null'):
            current_path = None
            continue
        hunk = HUNK_RE.match(line)
        if hunk:
            line_no = int(hunk.group(1))
            continue
        if current_path is None or not current_path.endswith('.java'):
            continue
        if line.startswith('+') and not line.startswith('+++'):
            result.append(f'{current_path}:{line_no}:{line[1:]}')
            line_no += 1
        elif not line.startswith('-'):
            line_no += 1
    return result


def collect_diff_lines(staged=False, base_ref=None):
    """读取暂存区或基线到 HEAD 的新增 Java 行。"""
    if staged:
        cmd = ['git', 'diff', '--cached', '-U0', '--no-color', '--', '*.java']
    else:
        cmd = ['git', 'diff', '-U0', '--no-color', f'{base_ref}...HEAD', '--', '*.java']
    diff_text = subprocess.run(cmd, check=True, capture_output=True, text=True).stdout
    return parse_added_java_lines(diff_text)


def read_git_source(path, staged=False):
    """按扫描模式读取对应版本的完整 Java 源文件。"""
    spec = f':{path}' if staged else f'HEAD:{path}'
    return subprocess.run(
        ['git', 'show', spec], check=True, capture_output=True, text=True
    ).stdout


def main():
    parser = argparse.ArgumentParser(description='检查新增 Java 代码中的全限定类型名')
    parser.add_argument('diff_file', nargs='?', help='已有新增行清单文件（供 pre-push 兼容调用）')
    parser.add_argument('--staged', action='store_true', help='检查暂存区新增 Java 行')
    parser.add_argument('--base-ref', help='检查指定基线到 HEAD 的新增 Java 行')
    args = parser.parse_args()

    if args.staged or args.base_ref:
        lines = collect_diff_lines(staged=args.staged, base_ref=args.base_ref)
        matches = findings(lines, lambda path: read_git_source(path, staged=args.staged))
        if matches:
            print('❌ 不通过 | code=JAVA_FQN_DIFF | gate=禁止新增 Java 全限定类型名', file=sys.stderr)
            for line in matches[:10]:
                print(f'  - {line}', file=sys.stderr)
            sys.exit(1)
        print('✅ 通过 | code=JAVA_FQN_DIFF | gate=禁止新增 Java 全限定类型名')
        return

    if not args.diff_file:
        parser.error('需要提供新增行清单路径，或指定 --staged / --base-ref')

    lines = Path(args.diff_file).read_text(encoding='utf-8').splitlines()
    matches = findings(lines, lambda path: read_git_source(path, staged=False))
    for line in matches[:10]:
        print(line)


if __name__ == '__main__':
    main()
