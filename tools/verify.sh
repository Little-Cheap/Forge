#!/usr/bin/env bash
# 本地冒烟验证：健康检查、租户隔离、配置写入审计、Mock 模型。
set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

PASS=0
FAIL=0
DEMO_TENANT="018f0000-0000-7000-8000-000000000001"
OTHER_TENANT="018f0000-0000-7000-8000-0000000000ff"

check_status() {
  local name="$1" url="$2" expected="$3"
  shift 3
  local code
  code="$(curl -s -o "${TMP_DIR}/body" -w '%{http_code}' "$@" "${url}")"
  if [ "${code}" = "${expected}" ]; then
    echo "PASS ${name} (HTTP ${code})"
    PASS=$((PASS + 1))
  else
    echo "FAIL ${name} 期望 HTTP ${expected}，实际 ${code}"
    sed -n '1,3p' "${TMP_DIR}/body"
    FAIL=$((FAIL + 1))
  fi
}

check_body_contains() {
  local name="$1" needle="$2" url="$3"
  shift 3
  local code
  code="$(curl -s -o "${TMP_DIR}/body" -w '%{http_code}' "$@" "${url}")"
  if [ "${code}" = "200" ] && grep -q "${needle}" "${TMP_DIR}/body"; then
    echo "PASS ${name}"
    PASS=$((PASS + 1))
  else
    echo "FAIL ${name} 响应未包含 ${needle}（HTTP ${code}）"
    sed -n '1,3p' "${TMP_DIR}/body"
    FAIL=$((FAIL + 1))
  fi
}

echo "== 健康检查 =="
check_status "forge-api health" "http://127.0.0.1:8081/actuator/health" 200
check_status "forge-runtime health" "http://127.0.0.1:8082/actuator/health" 200
check_status "forge-model-gateway health" "http://127.0.0.1:8083/actuator/health" 200
check_status "forge-channel-gateway health" "http://127.0.0.1:8084/channels/health" 200

echo
echo "== 控制面：身份 / 租户隔离 =="
check_body_contains "GET /api/v1/me 返回 demo 租户" '"tenantCode":"demo"' "http://127.0.0.1:8081/api/v1/me"
check_status "跨租户读取返回 404" "http://127.0.0.1:8081/api/v1/tenants/${OTHER_TENANT}" 404 \
  -H "X-Forge-Tenant: ${DEMO_TENANT}"

echo
echo "== 配置管理 + 审计落库 =="
check_status "PUT feature-flag 成功" "http://127.0.0.1:8081/api/v1/feature-flags/verify.flag" 200 \
  -X PUT -H 'Content-Type: application/json' \
  -d '{"enabled":true,"config":{"source":"verify.sh"}}'
check_body_contains "审计日志可查到写操作" 'feature.flag.update' \
  "http://127.0.0.1:8081/api/v1/audit-logs?action=feature.flag.update"

echo
echo "== 运行时骨架返回 501 =="
check_status "GET /api/v1/sessions 返回 501" "http://127.0.0.1:8082/api/v1/sessions" 501

echo
echo "== 模型网关 Mock =="
check_body_contains "POST /v1/chat/completions 非流式" 'choices' \
  "http://127.0.0.1:8083/v1/chat/completions" \
  -X POST -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","messages":[{"role":"user","content":"你好"}]}'

code="$(curl -s -N -o "${TMP_DIR}/sse" -w '%{http_code}' -X POST \
  -H 'Content-Type: application/json' -H 'Accept: text/event-stream' \
  -d '{"model":"forge-standard","stream":true,"messages":[{"role":"user","content":"你好"}]}' \
  "http://127.0.0.1:8083/v1/chat/completions")"
if [ "${code}" = "200" ] && grep -q 'data: ' "${TMP_DIR}/sse"; then
  echo "PASS POST /v1/chat/completions 流式 SSE"
  PASS=$((PASS + 1))
else
  echo "FAIL POST /v1/chat/completions 流式 SSE（HTTP ${code}）"
  FAIL=$((FAIL + 1))
fi

echo
echo "== 结果：PASS=${PASS} FAIL=${FAIL} =="
if [ "${FAIL}" -gt 0 ]; then
  exit 1
fi
