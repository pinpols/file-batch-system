#!/usr/bin/env python3
# 用途：复用现有 Maven 测试入口，执行固定批量调度业务验收场景并输出证据。
# 用法：python3 scripts/local/run-business-acceptance.py --list | --scenario lease-loss-recovery [--dry-run] [--json]。
"""固定场景、独立断言来源（既有测试类）、可复验的退出码与测试报告统计。"""

from __future__ import annotations

import argparse
import json
import subprocess
import time
import xml.etree.ElementTree as ET
from uuid import uuid4
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
REPORT_DIR = ROOT / "build/business-acceptance"

SCENARIOS: dict[str, dict[str, object]] = {
    "lease-loss-recovery": {
        "description": "任务租约失租/回收后重新领取，旧持有者不能完成新尝试",
        "module_tests": {
            "batch-orchestrator": ["PartitionLeaseReclaimSchedulerTest", "LeaseParentLifecycleSqlContractTest"],
            "batch-worker/core": ["WorkerTaskLeaseRenewerTest"],
        },
    },
    "duplicate-report": {
        "description": "重复回报与派发幂等：同一任务/节点只产生一次有效业务结果",
        "module_tests": {
            "batch-orchestrator": ["DefaultWorkflowNodeDispatchServiceIdempotencyTest", "DatabaseIdempotencyGuardTest"],
            "batch-worker/dispatch": ["HttpDispatchChannelIdempotencyTest"],
        },
    },
    "cross-tenant-rejection": {
        "description": "跨租户请求/任务被拒绝，租户隔离与等待记录归属保持独立",
        "module_tests": {
            "batch-orchestrator": ["MultiTenantIsolationIntegrationTest", "WaitingPartitionDispatchSchedulerTenantIsolationTest"],
        },
    },
    "dual-tenant-routing": {
        "description": "双租户各自正常查询/派发与越权拒绝；告警升级与等待分区按租户隔离",
        "module_tests": {
            "batch-orchestrator": [
                "MultiTenantIsolationIntegrationTest",
                "AlertEscalationTenantIsolationIntegrationTest",
                "WaitingPartitionDispatchSchedulerTenantIsolationTest",
            ],
            "batch-console-api": ["TenantScopeTest"],
        },
    },
    "lease-reclaim-old-report-rejected": {
        "description": "失租重领后旧 invocation 不得开始执行或上报，租约围栏只放行新领取者",
        "module_tests": {
            "batch-worker/core": ["QueuedBatchClaimLeaseFenceTest", "WorkerTaskLeaseRenewerTest"],
            "batch-orchestrator": ["PartitionLeaseReclaimSchedulerTest"],
        },
    },
    "batch-day-close-catch-up": {
        "description": "业务日关闭后补跑：结算调度与 Console 补跑申请/审批按租户和批日对账",
        "module_tests": {
            "batch-orchestrator": ["BatchDaySettleSchedulerTest"],
            "batch-console-api": ["ConsoleBatchDayCatchUpHttpIntegrationTest", "BatchDayCatchUpOperationSchemaIntegrationTest"],
        },
    },
}


def sh(command: list[str], cwd: Path = ROOT) -> tuple[int, str]:
    completed = subprocess.run(command, cwd=cwd, text=True, capture_output=True)
    return completed.returncode, (completed.stdout + completed.stderr).strip()


def source_state() -> dict[str, object]:
    sha = sh(["git", "rev-parse", "HEAD"])[1]
    dirty = bool(sh(["git", "status", "--porcelain"])[1])
    docker_code, _ = sh(["docker", "info"])
    return {"source_sha": sha, "worktree_dirty": dirty, "docker_available": docker_code == 0}


def command_for(module_tests: dict[str, list[str]], report_suffix: str) -> list[str]:
    return [
        "./mvnw",
        "-pl",
        ",".join(module_tests),
        "-am",
        "-Dtest=" + ",".join(test for tests in module_tests.values() for test in tests),
        "-Dsurefire.failIfNoSpecifiedTests=false",
        f"-Dsurefire.reportNameSuffix={report_suffix}",
        "-Dspotless.check.skip=true",
        "-Dpmd.skip=true",
        "-B",
        "test",
    ]


def surefire_summary(module_tests: dict[str, list[str]], report_suffix: str) -> dict[str, object]:
    reports = []
    executed_classes: dict[str, set[str]] = {module: set() for module in module_tests}
    tests = failures = errors = skipped = 0
    for module in module_tests:
        directory = ROOT / module / "target/surefire-reports"
        for path in directory.glob(f"TEST-*-{report_suffix}.xml"):
            root = ET.parse(path).getroot()
            reports.append(path.relative_to(ROOT).as_posix())
            for testcase in root.iter("testcase"):
                tests += 1
                failures += testcase.find("failure") is not None
                errors += testcase.find("error") is not None
                if testcase.find("skipped") is not None:
                    skipped += 1
                    continue
                classname = testcase.get("classname", "").removesuffix(f"({report_suffix})").strip()
                if classname:
                    executed_classes[module].add(classname.split("$", 1)[0].rsplit(".", 1)[-1])
    return {
        "tests": tests,
        "failures": failures,
        "errors": errors,
        "skipped": skipped,
        "reports": sorted(set(reports)),
        "executed_classes": {module: sorted(classes) for module, classes in executed_classes.items()},
    }


def validate_acceptance(
    module_tests: dict[str, list[str]], summary: dict[str, object], exit_code: int
) -> list[str]:
    problems: list[str] = []
    if exit_code != 0:
        problems.append(f"Maven 退出码 {exit_code}")
    tests = int(summary.get("tests", 0))
    if tests <= int(summary.get("skipped", 0)):
        problems.append("本轮没有执行任何 Surefire 用例")
    executed = summary["executed_classes"]
    for module, expected_tests in module_tests.items():
        for expected in expected_tests:
            if expected not in executed.get(module, []):
                problems.append(f"缺少指定测试类的本轮有效用例: {module}/{expected}")
    if int(summary.get("failures", 0)) or int(summary.get("errors", 0)):
        problems.append("存在失败或错误用例")
    return problems


def run_scenario(name: str, dry_run: bool) -> dict[str, object]:
    scenario = SCENARIOS[name]
    module_tests = scenario["module_tests"]
    report_suffix = "acceptance-preview" if dry_run else f"acceptance-{uuid4().hex}"
    command = command_for(module_tests, report_suffix)
    result = {
        "scenario": name,
        "description": scenario["description"],
        "modules": list(module_tests),
        "tests": [test for tests in module_tests.values() for test in tests],
        "command": " ".join(command),
        **source_state(),
    }
    if dry_run:
        return {**result, "status": "planned", "exit_code": None}
    started_wall = datetime.now(tz=timezone.utc).isoformat()
    started_monotonic = time.monotonic()
    code, output = sh(command)
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    log_path = REPORT_DIR / f"{name}-{report_suffix}.log"
    log_path.write_text(output, encoding="utf-8")
    try:
        summary = surefire_summary(module_tests, report_suffix)
    except (ET.ParseError, OSError) as exc:
        summary = {"tests": 0, "skipped": 0, "failures": 0, "errors": 0, "executed_classes": {}}
        problems = [f"无法读取本轮 Surefire 报告: {exc}"]
    else:
        problems = validate_acceptance(module_tests, summary, code)
    status = "passed" if not problems else "failed"
    return {
        **result,
        "status": status,
        "exit_code": code,
        "started_at": started_wall,
        "finished_at": datetime.now(tz=timezone.utc).isoformat(),
        "duration_seconds": round(time.monotonic() - started_monotonic, 1),
        "summary": summary,
        "log": str(log_path.relative_to(ROOT)),
        "problems": problems,
        "tail": output.splitlines()[-15:],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--list", action="store_true")
    parser.add_argument("--scenario", action="append", choices=sorted(SCENARIOS), default=[])
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()

    if args.list or not args.scenario:
        for name, scenario in sorted(SCENARIOS.items()):
            print(f"{name}: {scenario['description']}")
            for module, tests in scenario["module_tests"].items():
                print(f"  {module}: {', '.join(tests)}")
        return 0

    results = [run_scenario(name, args.dry_run) for name in args.scenario]
    if args.json:
        print(json.dumps({"scenarios": results}, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        for item in results:
            print(f"{item['scenario']}: {item['status']} exit={item['exit_code']}")
            if item.get("summary"):
                summary = item["summary"]
                print(
                    f"  tests={summary['tests']} failures={summary['failures']} "
                    f"errors={summary['errors']} skipped={summary['skipped']} log={item['log']}"
                )
    return 1 if any(item["status"] == "failed" for item in results) else 0


if __name__ == "__main__":
    raise SystemExit(main())
