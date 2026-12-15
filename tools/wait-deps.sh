#!/usr/bin/env bash
# 等待本地依赖端口就绪（PostgreSQL 5432 / Redis 6379 / MinIO 9000）。
set -euo pipefail

PORTS=(5432 6379 9000)
TIMEOUT_SECONDS=120

wait_port() {
  local port="$1"
  local waited=0
  while ! timeout 1 bash -c "</dev/tcp/127.0.0.1/${port}" 2>/dev/null; do
    sleep 1
    waited=$((waited + 1))
    if [ "${waited}" -ge "${TIMEOUT_SECONDS}" ]; then
      echo "[deps] 端口 ${port} 在 ${TIMEOUT_SECONDS}s 内未就绪，请检查 docker compose 日志" >&2
      return 1
    fi
  done
  echo "[deps] 端口 ${port} 已就绪"
}

for port in "${PORTS[@]}"; do
  wait_port "${port}"
done

echo "[deps] PostgreSQL / Redis / MinIO 均已就绪"
