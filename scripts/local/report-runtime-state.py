#!/usr/bin/env python3
# 用途：只读记录本地前后端运行态：源码 SHA、运行包、进程/端口、健康、容器镜像与可选 smoke。
# 用法：python3 scripts/local/report-runtime-state.py [--json] [--record [DIR]] [--smoke URL]。
"""回答“现在跑的是不是最新代码”；不启停服务，启停仍用 scripts/local/restart.sh。"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RUNTIME_DIR = ROOT / "build/runtime-jars"
DEFAULT_RECORD_DIR = ROOT / "build/runtime-state"


def sh(command: list[str]) -> str:
    completed = subprocess.run(command, text=True, capture_output=True)
    return completed.stdout.strip()


def artifact_state(path: Path) -> dict[str, object]:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        stat = os.fstat(handle.fileno())
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return {
        "path": path.relative_to(ROOT).as_posix(),
        "sha256": digest.hexdigest(),
        "inode": stat.st_ino,
        "mtime": datetime.fromtimestamp(stat.st_mtime, tz=timezone.utc).isoformat(),
    }


def open_jar_files(pid: int) -> dict[str, int]:
    output = subprocess.run(
        ["lsof", "-p", str(pid), "-Ffin"], text=True, capture_output=True
    ).stdout
    jars: dict[str, int] = {}
    inode = None
    for line in output.splitlines():
        if line.startswith("f"):
            inode = None
        elif line.startswith("i") and line[1:].isdigit():
            inode = int(line[1:])
        elif inode is not None and line.startswith("n") and line.endswith(".jar"):
            jars[line[1:]] = inode
    return jars


def application_jar(command: str, open_jars: dict[str, int], cwd: str | None) -> Path | None:
    marker = re.search(r"\s-jar\s+", command)
    if not marker:
        return None
    argument = command[marker.end():]
    matches = []
    for opened in map(Path, open_jars):
        arguments = [str(opened)]
        if cwd and opened.is_relative_to(cwd):
            arguments.append(opened.relative_to(cwd).as_posix())
        if any(re.match(rf'^{re.escape(form)}(?:\s|$)', argument)
               for path in arguments for form in (path, f"./{path}", f'"{path}"', f"'{path}'")):
            matches.append(opened)
    return matches[0] if len(matches) == 1 else None


def manifest_info(jar: Path, expected_inode: int | None = None) -> dict[str, str]:
    info: dict[str, str] = {}
    try:
        with jar.open("rb") as handle:
            if expected_inode is not None and os.fstat(handle.fileno()).st_ino != expected_inode:
                return info
            with zipfile.ZipFile(handle) as archive:
                text = archive.read("META-INF/MANIFEST.MF").decode("utf-8", errors="replace")
    except (OSError, KeyError, zipfile.BadZipFile):
        return info
    for line in text.splitlines():
        key, sep, value = line.partition(": ")
        if sep and key in {"Implementation-Version", "Implementation-Build-SHA", "Build-SHA", "Git-Commit"}:
            info[key] = value
    return info


def process_rows() -> list[dict[str, object]]:
    output = sh(["ps", "-axo", "pid=,lstart=,command="])
    rows: list[dict[str, object]] = []
    for line in output.splitlines():
        if "runtime-jars" not in line and "-exec.jar" not in line:
            continue
        match = re.match(r"\s*(\d+)\s+(\w{3}\s+\w{3}\s+\d+\s+\d{2}:\d{2}:\d{2}\s+\d{4})\s+(.*)", line)
        if not match:
            continue
        pid, started, command = match.groups()
        module = "unknown"
        jar_match = re.search(r"runtime-jars/([^/\s]+)-exec\.jar", command)
        if jar_match:
            module = jar_match.group(1)
        else:
            for candidate in ("orchestrator", "trigger", "console", "worker-import", "worker-export", "worker-process", "worker-dispatch", "worker-atomic"):
                if candidate in command:
                    module = candidate
                    break
        rows.append({"pid": int(pid), "module": module, "started": started, "command": command})
    return rows


def listening_ports(pid: int) -> list[int]:
    output = subprocess.run(
        ["lsof", "-nP", "-a", "-p", str(pid), "-iTCP", "-sTCP:LISTEN"],
        text=True,
        capture_output=True,
    ).stdout
    ports = []
    for line in output.splitlines()[1:]:
        match = re.search(r":(\d+)\s+\(LISTEN\)", line)
        if match:
            ports.append(int(match.group(1)))
    return sorted(set(ports))


def http_probe(url: str, timeout: float = 3.0) -> dict[str, object]:
    started = time.monotonic()
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:  # noqa: S310 - localhost probe
            body = response.read(512).decode("utf-8", errors="replace")
            return {
                "url": url,
                "status": response.status,
                "latency_ms": round((time.monotonic() - started) * 1000, 1),
                "body": body,
            }
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        return {"url": url, "status": None, "error": str(exc), "latency_ms": round((time.monotonic() - started) * 1000, 1)}


def process_cwd(pid: int) -> str | None:
    output = subprocess.run(
        ["lsof", "-a", "-p", str(pid), "-d", "cwd", "-Fn"], text=True, capture_output=True
    ).stdout
    for line in output.splitlines():
        if line.startswith("n"):
            return line[1:]
    return None


def frontend_state(frontend: Path) -> dict[str, object]:
    result: dict[str, object] = {
        "root": str(frontend),
        "exists": frontend.is_dir(),
        "source_sha": None,
        "package_version": None,
        "dist_mtime": None,
        "processes": [],
    }
    if not frontend.is_dir():
        return result
    code, sha = (0, sh(["git", "-C", str(frontend), "rev-parse", "HEAD"]))
    result["source_sha"] = sha if code == 0 else None
    package = frontend / "package.json"
    if package.is_file():
        try:
            result["package_version"] = json.loads(package.read_text(encoding="utf-8")).get("version")
        except json.JSONDecodeError:
            pass
    dist = frontend / "dist"
    if dist.is_dir():
        result["dist_mtime"] = datetime.fromtimestamp(dist.stat().st_mtime, tz=timezone.utc).isoformat()
    ps_output = sh(["ps", "-axo", "pid=,command="])
    for line in ps_output.splitlines():
        if "node" not in line and "vite" not in line:
            continue
        match = re.match(r"\s*(\d+)\s+(.*)", line)
        if not match:
            continue
        pid = int(match.group(1))
        cwd = process_cwd(pid)
        command = match.group(2)
        if not cwd or not cwd.startswith(str(frontend)):
            continue
        if "python3" in command or "bash -c" in command:
            continue
        if "vite" in command:
            role = "preview-server" if "preview" in command else "dev-server"
        else:
            role = "node-tooling"
        result["processes"].append(
            {
                "pid": pid,
                "role": role,
                "command": command,
                "cwd": cwd,
                "ports": listening_ports(pid),
            }
        )
    return result


def docker_inventory() -> dict[str, object]:
    """只读列出本项目 Compose 容器及其镜像 revision 标签，Docker 不可用时明确返回原因。"""
    if shutil.which("docker") is None:
        return {"available": False, "reason": "docker not found on PATH", "containers": []}
    project_name = os.environ.get("COMPOSE_PROJECT_NAME", "batch-platform")
    try:
        listed = subprocess.run(
            ["docker", "ps", "--filter", f"label=com.docker.compose.project={project_name}", "--format", "{{.ID}}"],
            text=True,
            capture_output=True,
            timeout=15,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        return {"available": False, "reason": f"docker ps failed: {exc}", "containers": []}
    if listed.returncode != 0:
        return {"available": False, "reason": (listed.stderr or "docker ps failed").strip(), "containers": []}
    ids = [line.strip() for line in listed.stdout.splitlines() if line.strip()]
    if not ids:
        return {"available": True, "containers": []}
    try:
        inspected = subprocess.run(
            ["docker", "inspect", *ids],
            text=True,
            capture_output=True,
            timeout=30,
            check=False,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        return {"available": False, "reason": f"docker inspect failed: {exc}", "containers": []}
    if inspected.returncode != 0:
        return {"available": False, "reason": (inspected.stderr or "docker inspect failed").strip(), "containers": []}
    try:
        items = json.loads(inspected.stdout or "[]")
    except json.JSONDecodeError as exc:
        return {"available": False, "reason": f"docker inspect returned invalid JSON: {exc}", "containers": []}
    containers = []
    for item in items:
        labels = (item.get("Config") or {}).get("Labels") or {}
        state = item.get("State") or {}
        image = (item.get("Config") or {}).get("Image") or ""
        name = str(item.get("Name") or "").lstrip("/")
        project = labels.get("com.docker.compose.project", "")
        if project != project_name:
            continue
        containers.append(
            {
                "name": name,
                "service": labels.get("com.docker.compose.service"),
                "project": project,
                "image": image,
                "image_id": item.get("Image"),
                "revision": labels.get("org.opencontainers.image.revision"),
                "state": state.get("Status"),
                "started_at": state.get("StartedAt"),
                "health": (state.get("Health") or {}).get("Status"),
            }
        )
    containers.sort(key=lambda row: str(row["name"]))
    return {"available": True, "containers": containers}


def record_target(directory: Path) -> Path:
    """按 UTC 月份切分留痕文件，避免单文件无限增长。"""
    stamp = datetime.now(tz=timezone.utc)
    return directory / f"runtime-state-{stamp:%Y-%m}.jsonl"


# 不持久化命令行、绝对路径、探测 URL、响应正文或可能包含连接信息的错误描述。
_PRIVATE_FIELDS = frozenset({
    "command", "cwd", "root", "open_jars", "application_jar", "url",
    "body", "error", "reason", "record_file",
})


def history_fields(value: object) -> object:
    if isinstance(value, dict):
        return {key: history_fields(item) for key, item in value.items() if key not in _PRIVATE_FIELDS}
    if isinstance(value, list):
        return [history_fields(item) for item in value]
    return value


def append_record(result: dict[str, object], directory: Path) -> Path:
    directory.mkdir(parents=True, exist_ok=True)
    target = record_target(directory)
    with target.open("a", encoding="utf-8") as handle:
        handle.write(json.dumps(history_fields(result), ensure_ascii=False, sort_keys=True) + "\n")
    return target


def parse_start_epoch(text: str) -> float | None:
    try:
        # ps lstart 使用本地时区；按本地时区解释后再与文件 mtime 的 epoch 比较。
        return datetime.strptime(text, "%a %b %d %H:%M:%S %Y").timestamp()
    except ValueError:
        return None


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json", action="store_true")
    parser.add_argument(
        "--record",
        nargs="?",
        const=str(DEFAULT_RECORD_DIR),
        metavar="DIR",
        help="追加一条运行态 JSONL 留痕；省略 DIR 时写入 build/runtime-state",
    )
    parser.add_argument("--smoke", action="append", default=[], help="Additional URL to probe")
    args = parser.parse_args()

    head = sh(["git", "-C", str(ROOT), "rev-parse", "HEAD"])
    dirty = bool(sh(["git", "-C", str(ROOT), "status", "--porcelain"]))
    artifacts = [artifact_state(jar) for jar in sorted(RUNTIME_DIR.glob("*.jar"))]
    processes = []
    for row in process_rows():
        pid = int(row["pid"])
        ports = listening_ports(pid)
        open_jars = open_jar_files(pid)
        app_jar = application_jar(str(row["command"]), open_jars, process_cwd(pid))
        manifest = manifest_info(app_jar, open_jars[str(app_jar)]) if app_jar else {}
        jar = next(
            (
                item
                for item in artifacts
                if ROOT / str(item["path"]) == app_jar and item["inode"] == open_jars[str(app_jar)]
            ),
            None,
        )
        start_epoch = parse_start_epoch(str(row["started"]))
        jar_mtime = None
        if jar:
            jar_mtime = datetime.fromisoformat(str(jar["mtime"])).timestamp()
        health = [
            http_probe(f"http://127.0.0.1:{port}/actuator/health")
            for port in ports
        ]
        processes.append(
            {
                **row,
                "ports": ports,
                "open_jars": list(open_jars),
                "application_jar": str(app_jar) if app_jar else None,
                "jar": jar,
                "artifact_matches_open_jar": jar is not None,
                "manifest": manifest,
                "source_sha_verified": bool(head) and head in (
                    manifest.get("Implementation-Build-SHA"), manifest.get("Build-SHA"), manifest.get("Git-Commit")
                ),
                "running_older_than_artifact": bool(jar_mtime and start_epoch and jar_mtime > start_epoch),
                "health": health,
            }
        )
    smoke = [http_probe(url) for url in args.smoke]
    head_commit_epoch = None
    code, commit_epoch = (0, sh(["git", "-C", str(ROOT), "log", "-1", "--format=%ct"]))
    if code == 0 and commit_epoch:
        head_commit_epoch = int(commit_epoch)
    for process in processes:
        jar = process.get("jar")
        if jar and head_commit_epoch:
            process["jar_built_after_head_commit"] = (
                datetime.fromisoformat(str(jar["mtime"])).timestamp() >= head_commit_epoch
            )
        else:
            process["jar_built_after_head_commit"] = None
    result = {
        "source_sha": head,
        "worktree_dirty": dirty,
        "artifacts": artifacts,
        "processes": processes,
        "containers": docker_inventory(),
        "frontend": frontend_state(ROOT.parent / "batch-console"),
        "smoke": smoke,
        "observed_at": datetime.now(tz=timezone.utc).isoformat(),
        "policy": "只读；启停使用 scripts/local/restart.sh 并按现有授权执行",
    }
    if args.record is not None:
        record_dir = Path(args.record).expanduser()
        if not record_dir.is_absolute():
            record_dir = ROOT / record_dir
        target = append_record(result, record_dir)
        result["record_file"] = (
            target.relative_to(ROOT).as_posix() if target.is_relative_to(ROOT) else str(target)
        )
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print(f"source: {head} (dirty={dirty})")
        print(f"runtime jars: {len(artifacts)}")
        for item in artifacts:
            print(f"  {item['path']} {item['sha256'][:12]} {item['mtime']}")
        print(f"running processes: {len(processes)}")
        for item in processes:
            print(
                f"  pid={item['pid']} module={item['module']} ports={item['ports']} "
                f"artifact_match={item['artifact_matches_open_jar']} source_sha_verified={item['source_sha_verified']} "
                f"stale={item['running_older_than_artifact']}"
            )
            for probe in item["health"]:
                print(f"    health {probe['url']} status={probe.get('status')}")
        frontend = result["frontend"]
        print(f"frontend: exists={frontend['exists']} sha={str(frontend['source_sha'])[:9]} version={frontend['package_version']} processes={len(frontend['processes'])}")
        containers = result["containers"]
        print(f"containers: available={containers['available']} count={len(containers['containers'])}")
        for item in containers["containers"]:
            print(
                f"  {item['name']} image={item['image']} revision={item['revision']} "
                f"health={item['health']} started={item['started_at']}"
            )
        if not containers["available"]:
            print(f"  reason: {containers['reason']}")
        for probe in smoke:
            print(f"  smoke {probe['url']} status={probe.get('status')} latency={probe.get('latency_ms')}ms")
        if result.get("record_file"):
            print(f"record: {result['record_file']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
