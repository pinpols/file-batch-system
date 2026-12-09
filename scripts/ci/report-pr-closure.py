#!/usr/bin/env python3
# 用途：只读核对 PR head、必需检查、合并 SHA、主干 Full CI 与分支/worktree 占用。
# 用法：python3 scripts/ci/report-pr-closure.py --pr 1547 [--json] [--check]。
"""输出收尾证据与可清理候选；不执行合并、删除分支或部署。"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys

ROOT = subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()


def sh(command: list[str], cwd: str = ROOT) -> tuple[int, str]:
    completed = subprocess.run(command, cwd=cwd, text=True, capture_output=True)
    return completed.returncode, (completed.stdout + completed.stderr).strip()


def gh_json(command: list[str]) -> tuple[int, object]:
    code, output = sh(command)
    if code != 0:
        return code, output
    try:
        return 0, json.loads(output)
    except json.JSONDecodeError:
        return 1, output


def worktrees() -> list[dict[str, str]] | None:
    code, output = sh(["git", "worktree", "list", "--porcelain"])
    if code != 0:
        return None
    entries: list[dict[str, str]] = []
    current: dict[str, str] = {}
    for line in output.splitlines():
        if not line:
            if current:
                entries.append(current)
                current = {}
            continue
        key, _, value = line.partition(" ")
        current[key] = value
    if current:
        entries.append(current)
    return entries


def github_repository(url: str) -> str | None:
    match = re.fullmatch(
        r"(?:https://github\.com/|ssh://git@github\.com/|git@github\.com:)([\w.-]+/[\w.-]+?)(?:\.git)?/?",
        url,
        re.IGNORECASE,
    )
    return match[1].lower() if match else None


def assess_branch_cleanup(
    *,
    head_sha: str | None,
    merge_in_main: bool,
    local_tip: str | None,
    remote_tip: str | None,
    worktree_branch_refs: list[str],
    branch_name: str,
    evidence_errors: list[str],
) -> tuple[list[dict[str, str]], list[str]]:
    """仅当本地/远端 tip 都等于 PR head 且未被占用时给出清理候选。"""
    candidates: list[dict[str, str]] = []
    problems: list[str] = list(evidence_errors)
    if not head_sha:
        return candidates, problems + ["PR head SHA 缺失"]
    if not merge_in_main:
        return candidates, problems + ["PR mergeCommit 不在 origin/main"]
    if local_tip and local_tip != head_sha:
        problems.append(f"本地分支 tip {local_tip[:9]} 已偏离 PR head {head_sha[:9]}")
    if remote_tip and remote_tip != head_sha:
        problems.append(f"远端分支 tip {remote_tip[:9]} 已偏离 PR head {head_sha[:9]}")
    if local_tip == head_sha and f"refs/heads/{branch_name}" in worktree_branch_refs:
        problems.append("PR 分支仍被 worktree 占用")
    if not problems and (local_tip == head_sha or remote_tip == head_sha):
        candidates.append(
            {
                "head_sha": head_sha,
                "local": "true" if local_tip == head_sha else "false",
                "remote": "true" if remote_tip == head_sha else "false",
                "reason": "本地/远端 tip 均等于 PR head 且未被 worktree 占用",
            }
        )
    return candidates, problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pr", type=int, required=True)
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()

    code, pr = gh_json(
        [
            "gh",
            "pr",
            "view",
            str(args.pr),
            "--json",
            "number,title,state,isDraft,url,headRefName,headRefOid,headRepository,headRepositoryOwner,baseRefName,mergeCommit,mergedAt",
        ]
    )
    if code != 0:
        print(f"unable to read PR #{args.pr}: {pr}", file=sys.stderr)
        return 2

    checks_code, checks = gh_json(["gh", "pr", "checks", str(args.pr), "--required", "--json", "name,state"])
    required_checks = checks if checks_code == 0 and isinstance(checks, list) else []
    failed_checks = [item for item in required_checks if str(item.get("state", "")).upper() != "SUCCESS"]

    merge_sha = (pr.get("mergeCommit") or {}).get("oid")
    merged = pr.get("state") == "MERGED"
    full_run = None
    if merged and merge_sha:
        run_code, runs = gh_json(
            [
                "gh",
                "run",
                "list",
                "--workflow",
                "Backend / Full CI gate",
                "--branch",
                "main",
                "--commit",
                str(merge_sha),
                "--limit",
                "1",
                "--json",
                "databaseId,status,conclusion,url,createdAt",
            ]
        )
        if run_code == 0 and isinstance(runs, list) and runs:
            full_run = runs[0]

    branch = pr.get("headRefName") or ""
    branch_ref = f"refs/heads/{branch}" if branch else ""
    evidence_errors: list[str] = []

    repo_code, repo = gh_json(["gh", "repo", "view", "--json", "nameWithOwner"])
    repo_slug = repo.get("nameWithOwner") if repo_code == 0 and isinstance(repo, dict) else None
    origin_code, origin_url = sh(["git", "remote", "get-url", "origin"])
    origin_slug = github_repository(origin_url) if origin_code == 0 else None
    repo_matches = bool(repo_slug and origin_slug == repo_slug.lower())
    if not repo_slug:
        evidence_errors.append("无法确认 gh 目标仓库")
    elif not repo_matches:
        evidence_errors.append("origin 与 gh 仓库不一致")
    head_repository = (pr.get("headRepository") or {}).get("name")
    head_owner = (pr.get("headRepositoryOwner") or {}).get("login")
    head_slug = f"{head_owner}/{head_repository}" if head_owner and head_repository else None
    if not head_slug or head_slug.lower() != origin_slug:
        evidence_errors.append("PR 来源仓库与 origin 不一致或不可确认")

    merge_in_main = False
    if merged and merge_sha and repo_matches and pr.get("baseRefName") == "main":
        fetch_code, _ = sh(["git", "fetch", "-q", "origin", "refs/heads/main:refs/remotes/origin/main"])
        if fetch_code:
            evidence_errors.append("无法刷新 origin/main")
        else:
            merge_in_main = sh(["git", "merge-base", "--is-ancestor", str(merge_sha), "refs/remotes/origin/main"])[0] == 0

    local_tip = None
    if branch_ref:
        local_code, local_output = sh(["git", "rev-parse", "--verify", branch_ref])
        if local_code == 0:
            local_tip = local_output.splitlines()[0]
        elif "unknown revision" not in local_output and "Needed a single revision" not in local_output:
            evidence_errors.append(f"无法查询本地分支 {branch_ref}: {local_output.splitlines()[-1] if local_output else 'unknown error'}")

    remote_tip = None
    if branch_ref:
        remote_code, remote_output = sh(["git", "ls-remote", "--heads", "origin", branch_ref])
        if remote_code != 0:
            evidence_errors.append(f"无法查询远端分支 {branch_ref}")
        elif remote_output:
            remote_tip = remote_output.split()[0]

    discovered_worktrees = worktrees()
    if discovered_worktrees is None:
        evidence_errors.append("无法核对工作树占用")
    branch_worktrees = [item for item in discovered_worktrees or [] if item.get("branch") == branch_ref]
    cleanup_candidates, cleanup_problems = assess_branch_cleanup(
        head_sha=str(pr.get("headRefOid") or "") or None,
        merge_in_main=merge_in_main,
        local_tip=local_tip,
        remote_tip=remote_tip,
        worktree_branch_refs=[branch_ref] if branch_worktrees else [],
        evidence_errors=evidence_errors,
        branch_name=branch,
    )
    problems: list[str] = []

    required_ok = bool(required_checks) and not failed_checks
    full_ok = bool(full_run) and full_run.get("conclusion") == "success"
    if merged and not merge_in_main:
        problems.append("merged PR 的 mergeCommit 不在 origin/main")
    if merged and not full_run:
        problems.append("未找到合并提交的主干 Full CI 运行")
    if merged and full_run and not full_ok:
        problems.append(f"主干 Full CI 结论为 {full_run.get('conclusion') or full_run.get('status')}")
    if not merged and not required_ok:
        problems.append("PR 未合并且必需检查未全部通过")
    problems = list(dict.fromkeys(problems + cleanup_problems))

    result = {
        "pr": args.pr,
        "repository": repo_slug,
        "origin": origin_slug,
        "head_repository": head_slug,
        "repository_matches": repo_matches,
        "url": pr.get("url"),
        "title": pr.get("title"),
        "state": pr.get("state"),
        "is_draft": pr.get("isDraft"),
        "head_ref": branch,
        "head_sha": pr.get("headRefOid"),
        "base_ref": pr.get("baseRefName"),
        "merge_sha": merge_sha,
        "merged_at": pr.get("mergedAt"),
        "merge_commit_in_main": merge_in_main,
        "required_checks": required_checks,
        "failed_required_checks": failed_checks,
        "main_full_ci": full_run,
        "main_full_ci_success": full_ok,
        "local_branch_exists": local_tip is not None,
        "local_branch_tip": local_tip,
        "remote_branch_exists": remote_tip is not None,
        "remote_branch_tip": remote_tip,
        "branch_ref": branch_ref,
        "worktrees": branch_worktrees,
        "cleanup_candidates": cleanup_candidates,
        "cleanup_problems": cleanup_problems,
        "problems": problems,
        "ok": not problems,
    }
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print(f"PR #{args.pr}: {pr.get('title')}")
        print(f"  state={pr.get('state')} draft={pr.get('isDraft')} head={branch}@{str(pr.get('headRefOid'))[:9]}")
        print(f"  merge={merge_sha or '-'} in_main={merge_in_main}")
        print(f"  required checks: {len(required_checks)} passed={len(required_checks) - len(failed_checks)}")
        for item in failed_checks:
            print(f"    FAILED {item.get('name')}: {item.get('state')}")
        if full_run:
            print(f"  main Full CI: {full_run.get('conclusion') or full_run.get('status')} {full_run.get('url')}")
        else:
            print("  main Full CI: -")
        for candidate in cleanup_candidates:
            print(f"  cleanup candidate: {candidate['head_sha'][:9]} (local={candidate['local']} remote={candidate['remote']})")
        for problem in problems:
            print(f"  ❌ {problem}")
        print("✅ 收尾证据完整" if not problems else "❌ 收尾证据不完整")
    return 1 if args.check and problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
