#!/usr/bin/env bash
# 用途：本地构建身份与进程生命周期留痕的共享函数。
# 用法：source 后调用 batch_build_revision <root>；batch_record_lifecycle <log_dir> <event> <module> <pid> <jar> [port]。
# 说明：
# 1) batch_build_revision 返回当前 commit，工作区有未提交改动时追加 -dirty；非 Git 目录返回 unknown。
# 2) batch_record_lifecycle 只追加 <log_dir>/lifecycle.jsonl，不参与启停决策；写入失败只告警，不影响启停结果。
# 3) 每条记录包含 UTC 时间、事件、模块、pid、端口、jar 相对路径、jar sha256、源码 commit 与工作区脏标记。
# 4) 文件超过 5 MiB 时按 UTC 时间戳归档为 lifecycle-<timestamp>.jsonl，避免无限增长。
# =========================================================
# local-build-identity.sh - 本地构建身份与进程生命周期留痕
# =========================================================

_BATCH_LIFECYCLE_MAX_BYTES=5242880

batch_build_revision() {
  local root="$1"
  local revision
  revision="$(git -C "$root" rev-parse HEAD 2>/dev/null || true)"
  if [[ -z "$revision" ]]; then
    printf 'unknown'
    return 0
  fi
  if [[ -n "$(git -C "$root" status --porcelain 2>/dev/null)" ]]; then
    revision="${revision}-dirty"
  fi
  printf '%s' "$revision"
}

_batch_lifecycle_json_escape() {
  sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

_batch_lifecycle_sha256() {
  local path="$1"
  [[ -f "$path" ]] || {
    printf 'unknown'
    return 0
  }
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$path" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$path" | awk '{print $1}'
  else
    printf 'unknown'
  fi
}

batch_record_lifecycle() {
  local log_dir="$1"
  local event="$2"
  local module="$3"
  local pid="$4"
  local jar="$5"
  local port="${6:-}"
  local root at commit dirty_json sha pid_json port_json jar_value target archive

  root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
  at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  commit="$(git -C "$root" rev-parse HEAD 2>/dev/null || printf 'unknown')"
  dirty_json="null"
  if git -C "$root" rev-parse --git-dir >/dev/null 2>&1; then
    if [[ -n "$(git -C "$root" status --porcelain 2>/dev/null)" ]]; then
      dirty_json=true
    else
      dirty_json=false
    fi
  fi
  sha="$(_batch_lifecycle_sha256 "$jar")"
  pid_json="null"
  [[ "$pid" =~ ^[0-9]+$ ]] && pid_json="$pid"
  port_json="null"
  [[ "$port" =~ ^[0-9]+$ ]] && port_json="$port"
  jar_value="$jar"
  if [[ -n "$jar" && "$jar" == "$root/"* ]]; then
    jar_value="${jar#"$root/"}"
  fi

  mkdir -p "$log_dir" 2>/dev/null || true
  target="$log_dir/lifecycle.jsonl"
  if [[ -f "$target" ]]; then
    local size
    size="$(wc -c <"$target" 2>/dev/null | tr -d '[:space:]')"
    if [[ "$size" =~ ^[0-9]+$ ]] && ((size > _BATCH_LIFECYCLE_MAX_BYTES)); then
      archive="$log_dir/lifecycle-$(date -u +%Y%m%dT%H%M%SZ).jsonl"
      mv "$target" "$archive" 2>/dev/null || true
    fi
  fi

  printf '{"event":"%s","at":"%s","module":"%s","pid":%s,"port":%s,"jar":"%s","jar_sha256":"%s","source_commit":"%s","worktree_dirty":%s}\n' \
    "$(printf '%s' "$event" | _batch_lifecycle_json_escape)" \
    "$at" \
    "$(printf '%s' "$module" | _batch_lifecycle_json_escape)" \
    "$pid_json" \
    "$port_json" \
    "$(printf '%s' "$jar_value" | _batch_lifecycle_json_escape)" \
    "$sha" \
    "$commit" \
    "$dirty_json" >>"$target" 2>/dev/null || {
    echo "WARNING: 生命周期留痕写入失败（不影响启停）: $target" >&2
    return 0
  }
}
