#!/usr/bin/env bash
# 停止 tools/run-local.sh 启动的服务。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PID_FILE="${ROOT_DIR}/.run/pids"

if [ ! -f "${PID_FILE}" ]; then
  echo "[stop] 没有记录在案的进程"
  exit 0
fi

while read -r pid name; do
  if [ -n "${pid}" ] && kill -0 "${pid}" 2>/dev/null; then
    echo "[stop] 停止 ${name} (pid=${pid})"
    kill "${pid}" 2>/dev/null || true
  fi
done < "${PID_FILE}"

sleep 3

while read -r pid name; do
  if [ -n "${pid}" ] && kill -0 "${pid}" 2>/dev/null; then
    echo "[stop] 强制停止 ${name} (pid=${pid})"
    kill -9 "${pid}" 2>/dev/null || true
  fi
done < "${PID_FILE}"

rm -f "${PID_FILE}"

# 本地应用驱动启动的静态服务器不会随 forge-api 退出，按产物目录清理。
if command -v pgrep >/dev/null 2>&1; then
  while read -r app_pid; do
    [ -z "${app_pid}" ] && continue
    echo "[stop] 停止应用本地单元 (pid=${app_pid})"
    kill "${app_pid}" 2>/dev/null || true
  done < <(pgrep -f "http.server .*${ROOT_DIR}/.run/apps" || true)
fi

echo "[stop] 完成"
