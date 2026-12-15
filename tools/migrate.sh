#!/usr/bin/env bash
# 以 migrate-only 模式依次执行各服务的 Flyway 迁移，复用服务自身的迁移配置。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

if [ -n "${JAVA_HOME:-}" ]; then
  JAVA_BIN="${JAVA_HOME}/bin/java"
else
  JAVA_BIN="java"
fi

SERVICES=(forge-api forge-runtime forge-model-gateway forge-channel-gateway)

resolve_jar() {
  local service="$1"
  local jar
  jar="$(find "${service}/target" -maxdepth 1 -name '*.jar' ! -name '*.original' 2>/dev/null | head -n 1)"
  if [ -z "${jar}" ]; then
    echo "[migrate] 未找到 ${service} 的可执行 jar，请先执行 make build" >&2
    exit 1
  fi
  echo "${jar}"
}

for service in "${SERVICES[@]}"; do
  jar="$(resolve_jar "${service}")"
  echo "[migrate] ${service} -> Flyway migrate"
  "${JAVA_BIN}" -jar "${jar}" \
    --spring.profiles.active=local \
    --forge.migrate-only=true \
    --logging.level.root=WARN
done

echo "[migrate] 全部 schema 迁移完成"
