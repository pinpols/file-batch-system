#!/usr/bin/env python3
# 用途：管理 Compose 发布的持久化状态机（流转校验、发布模式、审计轨迹与人工干预）。
# 用法：python3 scripts/deploy/release_state.py <init|transition|fail|pause|retry|cancel|mark-recovery|status> ...
"""Compose 发布的持久化状态机管理（状态流转校验、发布模式、审计轨迹与人工干预）。"""

from __future__ import annotations

import argparse
import getpass
import json
import os
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

VALID_MODES = frozenset({"STANDARD", "CANARY", "COORDINATED", "MAINTENANCE"})
VALID_ROLLOUT_ORDERS = frozenset({"control-first", "worker-first"})

TERMINAL_STATES = frozenset({"COMPLETED", "ROLLED_BACK", "CANCELLED"})

ALLOWED_TRANSITIONS: dict[str, frozenset[str]] = {
    "CREATED": frozenset({"PRECHECK", "FAILED", "CANCELLED"}),
    "PRECHECK": frozenset(
        {
            "QUIESCING",
            "MAINTENANCE_ENTERING",
            "MIGRATING",
            "CANARY",
            "PROMOTING",
            "FAILED",
            "PAUSED",
            "CANCELLED",
        }
    ),
    "QUIESCING": frozenset({"DRAINING", "FAILED", "PAUSED"}),
    "MAINTENANCE_ENTERING": frozenset({"DRAINING", "FAILED", "PAUSED"}),
    "DRAINING": frozenset({"MIGRATING", "PROMOTING", "FAILED", "PAUSED"}),
    "MIGRATING": frozenset({"CANARY", "PROMOTING", "COMPLETED", "FAILED", "PAUSED"}),
    "CANARY": frozenset({"VERIFYING", "FAILED", "PAUSED"}),
    "VERIFYING": frozenset({"PROMOTING", "FAILED", "PAUSED"}),
    "PROMOTING": frozenset({"POSTCHECK", "FAILED", "PAUSED"}),
    "POSTCHECK": frozenset({"RESUMING", "MAINTENANCE_EXITING", "COMPLETED", "FAILED", "PAUSED"}),
    "RESUMING": frozenset({"COMPLETED", "FAILED", "PAUSED"}),
    "MAINTENANCE_EXITING": frozenset({"COMPLETED", "FAILED", "PAUSED"}),
    "FAILED": frozenset({"PAUSED", "ROLLING_BACK", "FIXING_FORWARD", "RECOVERY_REQUIRED", "CANCELLED"}),
    "PAUSED": frozenset(
        {
            "RETRYING",
            "ROLLING_BACK",
            "FIXING_FORWARD",
            "RECOVERY_REQUIRED",
            "CANCELLED",
            "PROMOTING",
            "MIGRATING",
            "PRECHECK",
        }
    ),
    "RETRYING": frozenset(
        {
            "PRECHECK",
            "QUIESCING",
            "MAINTENANCE_ENTERING",
            "DRAINING",
            "MIGRATING",
            "CANARY",
            "VERIFYING",
            "PROMOTING",
            "POSTCHECK",
            "RESUMING",
            "MAINTENANCE_EXITING",
            "FAILED",
            "PAUSED",
        }
    ),
    "ROLLING_BACK": frozenset({"ROLLED_BACK", "RECOVERY_REQUIRED"}),
    "FIXING_FORWARD": frozenset({"PRECHECK", "MIGRATING", "PROMOTING", "COMPLETED", "RECOVERY_REQUIRED"}),
    "RECOVERY_REQUIRED": frozenset({"ROLLED_BACK", "ROLLING_BACK", "FIXING_FORWARD", "COMPLETED", "CANCELLED"}),
    "COMPLETED": frozenset({"ROLLING_BACK"}),
    "ROLLED_BACK": frozenset(),
    "CANCELLED": frozenset(),
}

ROLLBACK_ALLOWED_FROM = frozenset({"COMPLETED", "FAILED", "PAUSED", "RECOVERY_REQUIRED"})

VALID_STATES = frozenset(ALLOWED_TRANSITIONS.keys())


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")


def default_operator() -> str:
    return os.environ.get("BATCH_RELEASE_OPERATOR") or os.environ.get("GITHUB_ACTOR") or getpass.getuser()


def normalize_mode(raw: str) -> str:
    mode = raw.strip().upper()
    if mode not in VALID_MODES:
        raise ValueError(f"invalid release mode {raw!r}; expected one of {sorted(VALID_MODES)}")
    return mode


def normalize_rollout_order(raw: str) -> str:
    order = raw.strip().lower()
    if order not in VALID_ROLLOUT_ORDERS:
        raise ValueError(
            f"invalid rollout order {raw!r}; expected one of {sorted(VALID_ROLLOUT_ORDERS)}"
        )
    return order


def atomic_write_json(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(dir=str(path.parent), prefix=".release-state.", suffix=".tmp")
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
        os.replace(tmp_path, path)
    except Exception:
        if tmp_path.exists():
            tmp_path.unlink()
        raise


def load_state(path: Path) -> dict[str, Any]:
    if not path.is_file():
        raise FileNotFoundError(f"release state file not found: {path}")
    return json.loads(path.read_text(encoding="utf-8"))


def init_state(
    path: Path,
    *,
    environment: str,
    release_id: str,
    mode: str = "STANDARD",
    rollout_order: str = "control-first",
    operator: str | None = None,
    note: str = "",
    force: bool = False,
) -> dict[str, Any]:
    normalized_mode = normalize_mode(mode)
    normalized_order = normalize_rollout_order(rollout_order)
    if path.is_file() and not force:
        existing = load_state(path)
        existing_state = existing.get("state")
        if existing_state not in TERMINAL_STATES:
            raise RuntimeError(
                f"active release state exists ({existing.get('releaseId')} in state {existing_state}); "
                "resolve, rollback, cancel, or pass --force"
            )
    now = utc_now()
    actor = operator or default_operator()
    payload: dict[str, Any] = {
        "schemaVersion": 1,
        "environment": environment,
        "releaseId": release_id,
        "mode": normalized_mode,
        "rolloutOrder": normalized_order,
        "state": "CREATED",
        "lastCompletedStage": None,
        "failedStage": None,
        "failureReason": None,
        "operator": actor,
        "createdAt": now,
        "updatedAt": now,
        "history": [
            {
                "timestamp": now,
                "from": None,
                "to": "CREATED",
                "actor": actor,
                "note": note or f"initialized mode={normalized_mode} order={normalized_order}",
            }
        ],
    }
    atomic_write_json(path, payload)
    return payload


def transition_state(
    path: Path,
    target_state: str,
    *,
    operator: str | None = None,
    note: str = "",
    failure_reason: str | None = None,
) -> dict[str, Any]:
    target = target_state.strip().upper()
    if target not in VALID_STATES:
        raise ValueError(f"unknown release state: {target_state!r}")
    payload = load_state(path)
    current = str(payload["state"])
    allowed = ALLOWED_TRANSITIONS.get(current, frozenset())
    if target not in allowed:
        raise RuntimeError(f"illegal release state transition: {current} -> {target}")

    now = utc_now()
    actor = operator or default_operator()
    if target == "FAILED":
        payload["failedStage"] = current
        payload["failureReason"] = failure_reason or note or f"failed during {current}"
    elif current not in {"FAILED", "PAUSED", "RETRYING", "ROLLING_BACK", "RECOVERY_REQUIRED"}:
        payload["lastCompletedStage"] = current

    if target in {"COMPLETED", "ROLLED_BACK", "CANCELLED"}:
        payload["lastCompletedStage"] = target
    if current == "ROLLING_BACK" and target == "ROLLED_BACK":
        payload["rollbackStatus"] = "SUCCEEDED"
        if payload.get("rollbackToReleaseId"):
            payload["releaseId"] = payload["rollbackToReleaseId"]
    elif current == "ROLLING_BACK" and target == "RECOVERY_REQUIRED":
        payload["rollbackStatus"] = "FAILED"

    payload["state"] = target
    payload["operator"] = actor
    payload["updatedAt"] = now
    payload.setdefault("history", []).append(
        {
            "timestamp": now,
            "from": current,
            "to": target,
            "actor": actor,
            "note": note or (failure_reason or ""),
        }
    )
    atomic_write_json(path, payload)
    return payload


def begin_rollback(
    path: Path,
    *,
    target_release_id: str,
    source_release_id: str | None = None,
    operator: str | None = None,
    note: str = "",
) -> dict[str, Any]:
    if not target_release_id or not target_release_id.strip():
        raise ValueError("target_release_id must not be blank")
    payload = load_state(path)
    current = str(payload["state"])
    if current not in ROLLBACK_ALLOWED_FROM:
        raise RuntimeError(f"illegal release state transition: {current} -> ROLLING_BACK")

    from_release = (source_release_id or str(payload.get("releaseId") or "")).strip() or None
    to_release = target_release_id.strip()
    now = utc_now()
    actor = operator or default_operator()
    payload["rollbackFromReleaseId"] = from_release
    payload["rollbackToReleaseId"] = to_release
    payload["rollbackStatus"] = "IN_PROGRESS"
    payload["state"] = "ROLLING_BACK"
    payload["operator"] = actor
    payload["updatedAt"] = now
    payload.setdefault("history", []).append(
        {
            "timestamp": now,
            "from": current,
            "to": "ROLLING_BACK",
            "actor": actor,
            "note": note or f"rollback {from_release or 'unknown'} -> {to_release}",
        }
    )
    atomic_write_json(path, payload)
    return payload


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Persistent Compose release state machine.")
    sub = parser.add_subparsers(dest="command", required=True)

    p_init = sub.add_parser("init", help="Initialize a new release state in CREATED")
    p_init.add_argument("--state-file", required=True, type=Path)
    p_init.add_argument("--environment", required=True)
    p_init.add_argument("--release-id", required=True)
    p_init.add_argument("--mode", default="STANDARD")
    p_init.add_argument("--rollout-order", default="control-first")
    p_init.add_argument("--operator", default=None)
    p_init.add_argument("--note", default="")
    p_init.add_argument("--force", action="store_true")

    p_tr = sub.add_parser("transition", help="Transition release state with graph validation")
    p_tr.add_argument("--state-file", required=True, type=Path)
    p_tr.add_argument("--to", required=True)
    p_tr.add_argument("--operator", default=None)
    p_tr.add_argument("--note", default="")

    p_fail = sub.add_parser("fail", help="Record FAILED state with stage and reason")
    p_fail.add_argument("--state-file", required=True, type=Path)
    p_fail.add_argument("--reason", required=True)
    p_fail.add_argument("--operator", default=None)

    for simple_cmd, target in (
        ("pause", "PAUSED"),
        ("retry", "RETRYING"),
        ("cancel", "CANCELLED"),
        ("mark-recovery", "RECOVERY_REQUIRED"),
    ):
        p_cmd = sub.add_parser(simple_cmd, help=f"Transition release state to {target}")
        p_cmd.add_argument("--state-file", required=True, type=Path)
        p_cmd.add_argument("--operator", default=None)
        p_cmd.add_argument("--note", default="")

    p_rb = sub.add_parser("begin-rollback", help="Record rollback start from COMPLETED/FAILED/PAUSED/RECOVERY_REQUIRED")
    p_rb.add_argument("--state-file", required=True, type=Path)
    p_rb.add_argument("--target-release-id", required=True)
    p_rb.add_argument("--source-release-id", default=None)
    p_rb.add_argument("--operator", default=None)
    p_rb.add_argument("--note", default="")

    p_status = sub.add_parser("status", help="Print current release state JSON")
    p_status.add_argument("--state-file", required=True, type=Path)

    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.command == "init":
            result = init_state(
                args.state_file,
                environment=args.environment,
                release_id=args.release_id,
                mode=args.mode,
                rollout_order=args.rollout_order,
                operator=args.operator,
                note=args.note,
                force=args.force,
            )
        elif args.command == "transition":
            result = transition_state(
                args.state_file,
                args.to,
                operator=args.operator,
                note=args.note,
            )
        elif args.command == "fail":
            result = transition_state(
                args.state_file,
                "FAILED",
                operator=args.operator,
                failure_reason=args.reason,
                note=args.reason,
            )
        elif args.command == "pause":
            result = transition_state(args.state_file, "PAUSED", operator=args.operator, note=args.note)
        elif args.command == "retry":
            result = transition_state(args.state_file, "RETRYING", operator=args.operator, note=args.note)
        elif args.command == "cancel":
            result = transition_state(args.state_file, "CANCELLED", operator=args.operator, note=args.note)
        elif args.command == "mark-recovery":
            result = transition_state(
                args.state_file, "RECOVERY_REQUIRED", operator=args.operator, note=args.note
            )
        elif args.command == "begin-rollback":
            result = begin_rollback(
                args.state_file,
                target_release_id=args.target_release_id,
                source_release_id=args.source_release_id,
                operator=args.operator,
                note=args.note,
            )
        elif args.command == "status":
            result = load_state(args.state_file)
        else:
            raise ValueError(f"unsupported command: {args.command}")
    except (ValueError, RuntimeError, FileNotFoundError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2

    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
