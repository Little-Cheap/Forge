#!/usr/bin/env bash
# 后台启动四个服务（local profile），日志写入 .run/。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

if [ -n "${JAVA_HOME:-}" ]; then
  JAVA_BIN="${JAVA_HOME}/bin/java"
else
  JAVA_BIN="java"
fi

RUN_DIR="${ROOT_DIR}/.run"
PID_FILE="${RUN_DIR}/pids"
mkdir -p "${RUN_DIR}"
: > "${PID_FILE}"

SERVICES=(forge-api forge-runtime forge-model-gateway forge-channel-gateway)

resolve_jar() {
  local service="$1"
  local jar
  jar="$(find "${service}/target" -maxdepth 1 -name '*.jar' ! -name '*.original' 2>/dev/null | head -n 1)"
  if [ -z "${jar}" ]; then
    echo "[run] 未找到 ${service} 的可执行 jar，请先执行 make build" >&2
    exit 1
  fi
  echo "${jar}"
}

for service in "${SERVICES[@]}"; do
  jar="$(resolve_jar "${service}")"
  log="${RUN_DIR}/${service}.log"
  echo "[run] 启动 ${service}"
  nohup "${JAVA_BIN}" -jar "${jar}" --spring.profiles.active=local > "${log}" 2>&1 &
  echo "$! ${service}" >> "${PID_FILE}"
done

echo "[run] 等待服务健康检查..."
for _ in $(seq 1 "${FORGE_STARTUP_WAIT_SECONDS:-90}"); do
  unhealthy=0
  for port in 8081 8082 8083 8084; do
    if ! curl -fsS "http://127.0.0.1:${port}/actuator/health" >/dev/null 2>&1; then
      unhealthy=1
    fi
  done
  if [ "${unhealthy}" -eq 0 ]; then
    echo "[run] 四个服务均已就绪："
    echo "      forge-api            http://localhost:8081/actuator/health"
    echo "      forge-runtime        http://localhost:8082/actuator/health"
    echo "      forge-model-gateway  http://localhost:8083/v1/models"
    echo "      forge-channel-gateway http://localhost:8084/channels/health"
    exit 0
  fi
  sleep 1
done

echo "[run] 服务未在预期时间内全部就绪，请查看 .run/*.log" >&2
exit 1
