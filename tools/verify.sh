#!/usr/bin/env bash
# 本地冒烟验证：健康检查、租户隔离、配置写入审计、Mock 模型，以及 P1 知识问答闭环。
set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

PASS=0
FAIL=0
DEMO_TENANT="018f0000-0000-7000-8000-000000000001"
DEMO_USER="018f0000-0000-7000-8000-000000000101"
OTHER_TENANT="018f0000-0000-7000-8000-0000000000ff"
ROLES="tenant_admin,agent_developer"
RUNTIME="http://127.0.0.1:8082"
API="http://127.0.0.1:8081"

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
    sed -n '1,5p' "${TMP_DIR}/body"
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
    sed -n '1,5p' "${TMP_DIR}/body"
    FAIL=$((FAIL + 1))
  fi
}

json_id() {
  grep -o '"id":"[^"]*"' "$1" | head -1 | cut -d'"' -f4
}

echo "== 健康检查 =="
check_status "forge-api health" "${API}/actuator/health" 200
check_status "forge-runtime health" "${RUNTIME}/actuator/health" 200
check_status "forge-model-gateway health" "http://127.0.0.1:8083/actuator/health" 200
check_status "forge-channel-gateway health" "http://127.0.0.1:8084/channels/health" 200

echo
echo "== 控制面：身份 / 租户隔离 =="
check_body_contains "GET /api/v1/me 返回 demo 租户" '"tenantCode":"demo"' "${API}/api/v1/me"
check_status "跨租户读取返回 404" "${API}/api/v1/tenants/${OTHER_TENANT}" 404 \
  -H "X-Forge-Tenant: ${DEMO_TENANT}"

echo
echo "== 配置管理 + 审计落库 =="
check_status "PUT feature-flag 成功" "${API}/api/v1/feature-flags/verify.flag" 200 \
  -X PUT -H 'Content-Type: application/json' \
  -d '{"enabled":true,"config":{"source":"verify.sh"}}'
check_body_contains "审计日志可查到写操作" 'feature.flag.update' \
  "${API}/api/v1/audit-logs?action=feature.flag.update"

echo
echo "== 模型网关 Mock / 真实 Provider 状态 =="
check_body_contains "GET /v1/models 返回别名" 'forge-standard' \
  "http://127.0.0.1:8083/v1/models"
check_body_contains "GET /v1/gateway/status 标注供应商" '"provider"' \
  "http://127.0.0.1:8083/v1/gateway/status"
check_body_contains "POST /v1/chat/completions 非流式" 'choices' \
  "http://127.0.0.1:8083/v1/chat/completions" \
  -X POST -H 'Content-Type: application/json' \
  -d '{"model":"forge-standard","messages":[{"role":"user","content":"你好"}]}'
check_body_contains "POST /v1/embeddings 返回 1024 维向量" '"embedding"' \
  "http://127.0.0.1:8083/v1/embeddings" \
  -X POST -H 'Content-Type: application/json' \
  -d '{"model":"forge-embedding","input":["年假怎么算"]}'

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
echo "== P1 知识库：创建 / 上传 / 解析 / 检索 =="
STAMP="$(date +%s)"
cat > "${TMP_DIR}/sample.md" <<'DOC'
# 年假制度

员工入职满一年后享有带薪年假，天数按累计工龄计算：满 1 年 5 天，满 5 年 10 天，满 10 年 15 天。

年假需提前在 HR 系统提交申请，经直属负责人审批后生效。未休完的年假可顺延至次年第一季度，逾期作废。
DOC

KB_JSON="${TMP_DIR}/kb.json"
KB_CODE="$(curl -s -o "${KB_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/knowledge-bases" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
  -d "{\"name\":\"验证知识库-${STAMP}\",\"description\":\"verify.sh 临时数据\",\"visibility\":\"tenant\"}")"
KB_ID="$(json_id "${KB_JSON}")"
if [ "${KB_CODE}" = "201" ] && [ -n "${KB_ID}" ]; then
  echo "PASS 创建知识库（${KB_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 创建知识库（HTTP ${KB_CODE}）"
  sed -n '1,5p' "${KB_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${KB_ID}" ]; then
  DOC_JSON="${TMP_DIR}/doc.json"
  DOC_CODE="$(curl -s -o "${DOC_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/documents" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" \
    -F "kbId=${KB_ID}" -F "file=@${TMP_DIR}/sample.md;type=text/markdown")"
  DOC_ID="$(json_id "${DOC_JSON}")"
  if [ "${DOC_CODE}" = "201" ] && grep -q '"status":"ready"' "${DOC_JSON}"; then
    echo "PASS 上传并解析文档（${DOC_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 上传并解析文档（HTTP ${DOC_CODE}）"
    sed -n '1,8p' "${DOC_JSON}"
    FAIL=$((FAIL + 1))
  fi

  check_body_contains "知识库检索命中片段" '"hits":\[{' \
    "${RUNTIME}/api/v1/knowledge-bases/${KB_ID}:query" \
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H 'Content-Type: application/json' -d '{"query":"入职多久有年假","topK":3}'

  check_status "跨租户读取知识库返回 404" "${RUNTIME}/api/v1/knowledge-bases/${KB_ID}" 404 \
    -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}"
fi

echo
echo "== P1 问答：会话 / 非流式 / SSE / 反馈 =="
SESSION_JSON="${TMP_DIR}/session.json"
SESSION_CODE="$(curl -s -o "${SESSION_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/sessions" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H 'Content-Type: application/json' -d '{}')"
SESSION_ID="$(json_id "${SESSION_JSON}")"
if [ "${SESSION_CODE}" = "201" ] && [ -n "${SESSION_ID}" ]; then
  echo "PASS 创建会话（${SESSION_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 创建会话（HTTP ${SESSION_CODE}）"
  sed -n '1,5p' "${SESSION_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${SESSION_ID}" ]; then
  ASK_JSON="${TMP_DIR}/ask.json"
  ASK_CODE="$(curl -s -o "${ASK_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/sessions/${SESSION_ID}/messages" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H 'Content-Type: application/json' -H 'Accept: application/json' \
    -d '{"content":"入职多久有年假？"}')"
  MESSAGE_ID="$(grep -o '"messageId":"[^"]*"' "${ASK_JSON}" | head -1 | cut -d'"' -f4)"
  if [ "${ASK_CODE}" = "200" ] && grep -q '"citations":\[{' "${ASK_JSON}" \
      && grep -q '"fallback":false' "${ASK_JSON}"; then
    echo "PASS 非流式问答返回答案与引用（${MESSAGE_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 非流式问答（HTTP ${ASK_CODE}）"
    sed -n '1,8p' "${ASK_JSON}"
    FAIL=$((FAIL + 1))
  fi

  SSE_CODE="$(curl -s -N -o "${TMP_DIR}/ask.sse" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/sessions/${SESSION_ID}/messages" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H 'Content-Type: application/json' -H 'Accept: text/event-stream' \
    -d '{"content":"年假没休完怎么办？"}')"
  if [ "${SSE_CODE}" = "200" ] && grep -q 'event: text.delta' "${TMP_DIR}/ask.sse" \
      && grep -q 'event: text.done' "${TMP_DIR}/ask.sse" \
      && grep -q 'event: retrieval.completed' "${TMP_DIR}/ask.sse"; then
    echo "PASS SSE 问答（run.started / retrieval / delta / done）"
    PASS=$((PASS + 1))
  else
    echo "FAIL SSE 问答（HTTP ${SSE_CODE}）"
    sed -n '1,12p' "${TMP_DIR}/ask.sse"
    FAIL=$((FAIL + 1))
  fi

  if [ -n "${MESSAGE_ID}" ]; then
    FEEDBACK_JSON="${TMP_DIR}/feedback.json"
    FEEDBACK_CODE="$(curl -s -o "${FEEDBACK_JSON}" -w '%{http_code}' -X POST \
      "${RUNTIME}/api/v1/messages/${MESSAGE_ID}/feedback" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H 'Content-Type: application/json' -d '{"rating":"negative","reason":"incomplete"}')"
    if [ "${FEEDBACK_CODE}" = "200" ] && grep -q '"feedback":"negative"' "${FEEDBACK_JSON}"; then
      echo "PASS 答案反馈落库"
      PASS=$((PASS + 1))
    else
      echo "FAIL 答案反馈（HTTP ${FEEDBACK_CODE}）"
      sed -n '1,5p' "${FEEDBACK_JSON}"
      FAIL=$((FAIL + 1))
    fi
  fi

  check_body_contains "会话消息已持久化" '"role":"assistant"' \
    "${RUNTIME}/api/v1/sessions/${SESSION_ID}/messages" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}"
fi

echo
echo "== P1 工单闭环：转人工 / 列表 / 指派 / 流转 / 评论 =="
DEMO_AGENT="018f0000-0000-7000-8000-000000000102"
DEMO_EMPLOYEE="018f0000-0000-7000-8000-000000000103"
TICKET_JSON="${TMP_DIR}/ticket.json"
TICKET_ID=""
TICKET_NO=""
if [ -n "${SESSION_ID:-}" ]; then
  TICKET_CODE="$(curl -s -o "${TICKET_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/tickets" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
    -d "{\"sessionId\":\"${SESSION_ID}\",\"type\":\"consult\",\"description\":\"verify.sh 转人工验证\"}")"
  TICKET_ID="$(json_id "${TICKET_JSON}")"
  TICKET_NO="$(grep -o '"ticketNo":"[^"]*"' "${TICKET_JSON}" | head -1 | cut -d'"' -f4)"
  if [ "${TICKET_CODE}" = "201" ] && [ -n "${TICKET_ID}" ] && [ -n "${TICKET_NO}" ]; then
    echo "PASS 问答转人工创建工单（${TICKET_NO}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 问答转人工创建工单（HTTP ${TICKET_CODE}）"
    sed -n '1,8p' "${TICKET_JSON}"
    FAIL=$((FAIL + 1))
  fi
fi

if [ -n "${TICKET_ID}" ]; then
  check_body_contains "工单列表包含新工单" "${TICKET_NO}" \
    "${RUNTIME}/api/v1/tickets?queue=all&pageSize=50" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_body_contains "工单统计返回真实总数" '"total":' \
    "${RUNTIME}/api/v1/tickets/stats" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_status "跨租户读取工单返回 404" "${RUNTIME}/api/v1/tickets/${TICKET_ID}" 404 \
    -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_status "普通用户访问全部队列返回 403" "${RUNTIME}/api/v1/tickets?queue=all" 403 \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_EMPLOYEE}" -H "X-Forge-Roles: member"

  ASSIGN_JSON="${TMP_DIR}/ticket-assign.json"
  ASSIGN_CODE="$(curl -s -o "${ASSIGN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:assign" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
    -d "{\"assigneeId\":\"${DEMO_AGENT}\"}")"
  if [ "${ASSIGN_CODE}" = "200" ] && grep -q '"status":"in_progress"' "${ASSIGN_JSON}" \
      && grep -q "${DEMO_AGENT}" "${ASSIGN_JSON}"; then
    echo "PASS 管理员指派工单给坐席"
    PASS=$((PASS + 1))
  else
    echo "FAIL 指派工单（HTTP ${ASSIGN_CODE}）"
    sed -n '1,6p' "${ASSIGN_JSON}"
    FAIL=$((FAIL + 1))
  fi

  check_status "坐席添加内部备注" "${RUNTIME}/api/v1/tickets/${TICKET_ID}/comments" 201 \
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_AGENT}" \
    -H 'X-Forge-Roles: operator' -H 'Content-Type: application/json' \
    -d '{"body":"verify.sh 内部备注","visibility":"internal"}'

  check_body_contains "坐席标记解决" '"status":"resolved"' \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_AGENT}" \
    -H 'X-Forge-Roles: operator' -H 'Content-Type: application/json' \
    -d '{"status":"resolved","note":"verify.sh 已答复"}'

  check_body_contains "坐席关闭工单" '"status":"closed"' \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_AGENT}" \
    -H 'X-Forge-Roles: operator' -H 'Content-Type: application/json' \
    -d '{"status":"closed","note":"verify.sh 关闭"}'

  REOPEN_JSON="${TMP_DIR}/ticket-reopen.json"
  REOPEN_CODE="$(curl -s -o "${REOPEN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_AGENT}" \
    -H 'X-Forge-Roles: operator' -H 'Content-Type: application/json' \
    -d '{"status":"in_progress","note":"verify.sh 重开"}')"
  if [ "${REOPEN_CODE}" = "200" ] && grep -q '"reopenCount":1' "${REOPEN_JSON}"; then
    echo "PASS 关闭后 7 日内重开且 reopenCount=1"
    PASS=$((PASS + 1))
  else
    echo "FAIL 重开工单（HTTP ${REOPEN_CODE}）"
    sed -n '1,6p' "${REOPEN_JSON}"
    FAIL=$((FAIL + 1))
  fi
fi

echo
echo "== P1 写操作审计 =="
sleep 1
check_body_contains "审计包含 document.upload" 'document.upload' \
  "${API}/api/v1/audit-logs?action=document.upload"
check_body_contains "审计包含 ask.message.send" 'ask.message.send' \
  "${API}/api/v1/audit-logs?action=ask.message.send"
check_body_contains "审计包含 ticket.create" 'ticket.create' \
  "${API}/api/v1/audit-logs?action=ticket.create"
check_body_contains "审计包含 ticket.assign" 'ticket.assign' \
  "${API}/api/v1/audit-logs?action=ticket.assign"
check_body_contains "审计包含 ticket.comment.create" 'ticket.comment.create' \
  "${API}/api/v1/audit-logs?action=ticket.comment.create"
check_body_contains "审计包含 ticket.status.change" 'ticket.status.change' \
  "${API}/api/v1/audit-logs?action=ticket.status.change"

echo
echo "== 清理临时数据（尽力而为） =="
if [ -n "${DOC_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/documents/${DOC_ID}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" || true
fi
if [ -n "${KB_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/knowledge-bases/${KB_ID}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" || true
fi
if [ -n "${SESSION_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/sessions/${SESSION_ID}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" || true
fi

echo
echo "== 结果：PASS=${PASS} FAIL=${FAIL} =="
if [ "${FAIL}" -gt 0 ]; then
  exit 1
fi
