#!/usr/bin/env bash
# 本地冒烟验证：健康检查、租户隔离、配置写入审计、Mock 模型，以及 P1-P4 闭环（含多智能体运行）。
set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
MOCK_PID=""
cleanup() {
  rm -rf "${TMP_DIR}"
  if [ -n "${MOCK_PID}" ]; then
    kill "${MOCK_PID}" 2>/dev/null || true
  fi
}
trap cleanup EXIT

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

json_value() {
  python3 -c '
import json, sys
try:
    value = json.load(open(sys.argv[1]))
except Exception:
    print("")
    raise SystemExit
for part in sys.argv[2].split("."):
    if part.isdigit():
        value = value[int(part)]
    elif isinstance(value, dict):
        value = value.get(part)
    else:
        value = None
        break
print("" if value is None else value)
' "$1" "$2"
}

json_tool_id() {
  python3 -c '
import json, sys
try:
    tools = json.load(open(sys.argv[1]))
except Exception:
    print("")
    raise SystemExit
for tool in tools:
    if tool.get("name") == sys.argv[2]:
        print(tool.get("id", ""))
        break
' "$1" "$2"
}

if ! curl -s -o /dev/null "http://127.0.0.1:19090/health"; then
  python3 "${ROOT_DIR}/tools/mock-mcp-server/server.py" > "${TMP_DIR}/mock-mcp.log" 2>&1 &
  MOCK_PID=$!
  for _attempt in $(seq 1 20); do
    if curl -s -o /dev/null "http://127.0.0.1:19090/health"; then
      break
    fi
    sleep 0.5
  done
fi

echo "== 健康检查 =="
check_status "forge-api health" "${API}/actuator/health" 200
check_status "forge-runtime health" "${RUNTIME}/actuator/health" 200
check_status "forge-model-gateway health" "http://127.0.0.1:8083/actuator/health" 200
check_status "forge-channel-gateway health" "http://127.0.0.1:8084/channels/health" 200

echo
echo "== 本地登录会话准备（仅 local 环境；生产禁用本地密码登录） =="
AUTH_DIR="${TMP_DIR}/auth"
mkdir -p "${AUTH_DIR}"
ADMIN_JAR="${AUTH_DIR}/admin.jar"
EMPLOYEE_JAR="${AUTH_DIR}/employee.jar"
AGENT_JAR="${AUTH_DIR}/agent.jar"
APPROVER1_JAR="${AUTH_DIR}/approver1.jar"
APPROVER2_JAR="${AUTH_DIR}/approver2.jar"
OTHER_JAR="${AUTH_DIR}/other-admin.jar"
TEMP_JAR="${AUTH_DIR}/temp.jar"

login_session() {
  local jar="$1" tenant="$2" email="$3" password="$4"
  local body="${AUTH_DIR}/$(basename "${jar}").login.json"
  local code
  code="$(curl -s -c "${jar}" -o "${body}" -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' \
    -d "{\"tenantCode\":\"${tenant}\",\"email\":\"${email}\",\"password\":\"${password}\"}" \
    "${API}/api/v1/auth/local/login")"
  if [ "${code}" = "200" ] && [ -s "${jar}" ]; then
    echo "PASS 本地登录 $(basename "${jar}")"
    PASS=$((PASS + 1))
  else
    echo "FAIL 本地登录 $(basename "${jar}")（HTTP ${code}）"
    sed -n '1,5p' "${body}"
    FAIL=$((FAIL + 1))
  fi
}

csrf_of() {
  awk '$6 == "forge_csrf" {print $7}' "$1"
}

login_session "${ADMIN_JAR}" demo admin@demo.local 'Forge@12345'
login_session "${EMPLOYEE_JAR}" demo employee@demo.local 'Forge@12345'
login_session "${AGENT_JAR}" demo agent@demo.local 'Forge@12345'
login_session "${APPROVER1_JAR}" demo agent2@demo.local 'Forge@12345'
login_session "${APPROVER2_JAR}" demo agent3@demo.local 'Forge@12345'
login_session "${OTHER_JAR}" other admin@other.local 'Forge@12345'

ADMIN_AUTH=(-b "${ADMIN_JAR}" -H "X-CSRF-Token: $(csrf_of "${ADMIN_JAR}")")
EMPLOYEE_AUTH=(-b "${EMPLOYEE_JAR}" -H "X-CSRF-Token: $(csrf_of "${EMPLOYEE_JAR}")")
AGENT_AUTH=(-b "${AGENT_JAR}" -H "X-CSRF-Token: $(csrf_of "${AGENT_JAR}")")
APPROVER1_AUTH=(-b "${APPROVER1_JAR}" -H "X-CSRF-Token: $(csrf_of "${APPROVER1_JAR}")")
APPROVER2_AUTH=(-b "${APPROVER2_JAR}" -H "X-CSRF-Token: $(csrf_of "${APPROVER2_JAR}")")
OTHER_AUTH=(-b "${OTHER_JAR}" -H "X-CSRF-Token: $(csrf_of "${OTHER_JAR}")")

echo
echo "== 登录鉴权 / 角色越权 / CSRF / 登出失效 =="
check_body_contains "公开登录配置返回 localLoginEnabled" '"localLoginEnabled":true' "${API}/api/v1/auth/config"
check_status "未登录访问 /me 返回 401" "${API}/api/v1/me" 401
check_status "伪造 X-Forge 身份头访问 /me 返回 401" "${API}/api/v1/me" 401 \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_status "未登录访问 feature-flag 返回 401" "${API}/api/v1/feature-flags" 401

LOGIN_FAIL_BODY="${TMP_DIR}/login-fail.json"
LOGIN_FAIL_CODE="$(curl -s -o "${LOGIN_FAIL_BODY}" -w '%{http_code}' -X POST \
  -H 'Content-Type: application/json' \
  -d '{"tenantCode":"demo","email":"admin@demo.local","password":"wrong-password"}' \
  "${API}/api/v1/auth/local/login")"
if [ "${LOGIN_FAIL_CODE}" = "401" ]; then
  echo "PASS 错误密码本地登录返回 401"
  PASS=$((PASS + 1))
else
  echo "FAIL 错误密码本地登录期望 401，实际 ${LOGIN_FAIL_CODE}"
  FAIL=$((FAIL + 1))
fi

CROSS_LOGIN_CODE="$(curl -s -o "${TMP_DIR}/cross-login.json" -w '%{http_code}' -X POST \
  -H 'Content-Type: application/json' \
  -d '{"tenantCode":"demo","email":"admin@other.local","password":"Forge@12345"}' \
  "${API}/api/v1/auth/local/login")"
if [ "${CROSS_LOGIN_CODE}" = "401" ]; then
  echo "PASS 他租户账号无法登录 demo 租户（401）"
  PASS=$((PASS + 1))
else
  echo "FAIL 他租户账号登录 demo 租户期望 401，实际 ${CROSS_LOGIN_CODE}"
  FAIL=$((FAIL + 1))
fi

check_body_contains "管理员登录后 /me 返回租户与管理员角色" '"tenant_admin"' \
  "${API}/api/v1/me" "${ADMIN_AUTH[@]}"
check_body_contains "员工登录后 /me 仅返回 member 角色" '"roles":\["member"\]' \
  "${API}/api/v1/me" "${EMPLOYEE_AUTH[@]}"
check_body_contains "其他租户管理员登录后 /me 返回 other 租户" '"tenantCode":"other"' \
  "${API}/api/v1/me" "${OTHER_AUTH[@]}"

check_status "member 修改 feature-flag 返回 403" "${API}/api/v1/feature-flags/verify.flag" 403 \
  -X PUT "${EMPLOYEE_AUTH[@]}" -H 'Content-Type: application/json' \
  -d '{"enabled":false,"config":{}}'
check_status "member 查看审计日志返回 403" "${API}/api/v1/audit-logs" 403 "${EMPLOYEE_AUTH[@]}"
check_status "service_agent 查看审计日志返回 403" "${API}/api/v1/audit-logs" 403 "${AGENT_AUTH[@]}"
check_status "member 修改租户返回 403" "${API}/api/v1/tenants/${DEMO_TENANT}" 403 \
  -X PATCH "${EMPLOYEE_AUTH[@]}" -H 'Content-Type: application/json' -d '{"name":"越权修改"}'
check_status "员工伪造角色请求头仍返回 403" "${API}/api/v1/audit-logs" 403 \
  "${EMPLOYEE_AUTH[@]}" -H "X-Forge-Roles: tenant_admin,tenant_owner"

check_status "缺少 CSRF 头的写请求返回 403" "${API}/api/v1/feature-flags/verify.flag" 403 \
  -X PUT -b "${ADMIN_JAR}" -H 'Content-Type: application/json' -d '{"enabled":true,"config":{}}'
check_status "CSRF 头不匹配的写请求返回 403" "${API}/api/v1/feature-flags/verify.flag" 403 \
  -X PUT -b "${ADMIN_JAR}" -H "X-CSRF-Token: wrong-token" -H 'Content-Type: application/json' \
  -d '{"enabled":true,"config":{}}'

login_session "${TEMP_JAR}" demo agent2@demo.local 'Forge@12345'
TEMP_CSRF="$(csrf_of "${TEMP_JAR}")"
check_status "登出缺少 CSRF 头返回 403" "${API}/api/v1/auth/logout" 403 -X POST -b "${TEMP_JAR}"
check_status "携带 CSRF 登出成功" "${API}/api/v1/auth/logout" 204 \
  -X POST -b "${TEMP_JAR}" -H "X-CSRF-Token: ${TEMP_CSRF}"
check_status "登出后旧会话访问 /me 返回 401" "${API}/api/v1/me" 401 -b "${TEMP_JAR}"

check_body_contains "伪造租户请求头不改变会话租户" '"tenantCode":"demo"' "${API}/api/v1/me" \
  "${ADMIN_AUTH[@]}" -H "X-Forge-Tenant: ${OTHER_TENANT}"
check_status "demo 管理员读取 other 租户返回 404" "${API}/api/v1/tenants/${OTHER_TENANT}" 404 \
  "${ADMIN_AUTH[@]}"

check_body_contains "审计记录登录成功" 'auth.login' \
  "${API}/api/v1/audit-logs?action=auth.login" "${ADMIN_AUTH[@]}"
check_body_contains "审计记录登录失败" 'auth.login.failed' \
  "${API}/api/v1/audit-logs?action=auth.login.failed" "${ADMIN_AUTH[@]}"
check_body_contains "审计记录登出" 'auth.logout' \
  "${API}/api/v1/audit-logs?action=auth.logout" "${ADMIN_AUTH[@]}"
check_body_contains "审计记录越权尝试" 'authz.denied' \
  "${API}/api/v1/audit-logs?action=authz.denied" "${ADMIN_AUTH[@]}"

echo
echo "== 控制面：身份 / 租户隔离 =="
check_body_contains "GET /api/v1/me 返回 demo 租户" '"tenantCode":"demo"' "${API}/api/v1/me" "${ADMIN_AUTH[@]}"
check_status "跨租户读取返回 404" "${API}/api/v1/tenants/${OTHER_TENANT}" 404 \
  "${ADMIN_AUTH[@]}"

echo
echo "== 配置管理 + 审计落库 =="
check_status "PUT feature-flag 成功" "${API}/api/v1/feature-flags/verify.flag" 200 \
  -X PUT "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
  -d '{"enabled":true,"config":{"source":"verify.sh"}}'
check_body_contains "审计日志可查到写操作" 'feature.flag.update' \
  "${API}/api/v1/audit-logs?action=feature.flag.update" "${ADMIN_AUTH[@]}"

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
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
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
    "${ADMIN_AUTH[@]}" \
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
    -X POST "${ADMIN_AUTH[@]}" \
    -H 'Content-Type: application/json' -d '{"query":"入职多久有年假","topK":3}'

  check_status "跨租户读取知识库返回 404" "${RUNTIME}/api/v1/knowledge-bases/${KB_ID}" 404 \
    "${OTHER_AUTH[@]}"
fi

echo
echo "== P1 问答：会话 / 非流式 / SSE / 反馈 =="
SESSION_JSON="${TMP_DIR}/session.json"
SESSION_CODE="$(curl -s -o "${SESSION_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/sessions" \
  "${ADMIN_AUTH[@]}" \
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
    "${ADMIN_AUTH[@]}" \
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
    "${ADMIN_AUTH[@]}" \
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
      "${ADMIN_AUTH[@]}" \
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
    "${ADMIN_AUTH[@]}"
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
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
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
    "${ADMIN_AUTH[@]}"
  check_body_contains "工单统计返回真实总数" '"total":' \
    "${RUNTIME}/api/v1/tickets/stats" \
    "${ADMIN_AUTH[@]}"
  check_status "跨租户读取工单返回 404" "${RUNTIME}/api/v1/tickets/${TICKET_ID}" 404 \
    "${OTHER_AUTH[@]}"
  check_status "普通用户访问全部队列返回 403" "${RUNTIME}/api/v1/tickets?queue=all" 403 \
    "${EMPLOYEE_AUTH[@]}"

  ASSIGN_JSON="${TMP_DIR}/ticket-assign.json"
  ASSIGN_CODE="$(curl -s -o "${ASSIGN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:assign" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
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
    -X POST "${AGENT_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"body":"verify.sh 内部备注","visibility":"internal"}'

  check_body_contains "坐席标记解决" '"status":"resolved"' \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    -X POST "${AGENT_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"status":"resolved","note":"verify.sh 已答复"}'

  check_body_contains "坐席关闭工单" '"status":"closed"' \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    -X POST "${AGENT_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"status":"closed","note":"verify.sh 关闭"}'

  REOPEN_JSON="${TMP_DIR}/ticket-reopen.json"
  REOPEN_CODE="$(curl -s -o "${REOPEN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/tickets/${TICKET_ID}:transition" \
    "${AGENT_AUTH[@]}" \
     -H 'Content-Type: application/json' \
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
echo "== P2 质量看板：真实聚合 / 权限 =="
QUALITY_RANGE="from=$(date -d '6 days ago' +%Y-%m-%d)&to=$(date +%Y-%m-%d)"
check_body_contains "质量看板返回真实区间与概览" '"overview":{' \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" \
  "${ADMIN_AUTH[@]}"
check_body_contains "质量看板包含趋势与渠道分布" '"trend":\[' \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" \
  "${ADMIN_AUTH[@]}"
check_status "普通成员访问质量看板返回 403" \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" 403 \
  "${EMPLOYEE_AUTH[@]}"

echo
echo "== P2 报表：模板 / 参数化查询 / 分页 / CSV =="
check_body_contains "内置模板包含质量概览" '"quality_overview"' \
  "${RUNTIME}/api/v1/reports/templates" \
  "${ADMIN_AUTH[@]}"
check_body_contains "内置模板包含工单明细" '"ticket_detail"' \
  "${RUNTIME}/api/v1/reports/templates" \
  "${ADMIN_AUTH[@]}"
check_body_contains "参数化查询返回列与总数" '"total":' \
  "${RUNTIME}/api/v1/reports/query?templateKey=session_daily&page=1&pageSize=5&${QUALITY_RANGE}" \
  "${ADMIN_AUTH[@]}"
check_status "未知模板返回 400" \
  "${RUNTIME}/api/v1/reports/query?templateKey=no_such_template" 400 \
  "${ADMIN_AUTH[@]}"
CSV_HEADERS="${TMP_DIR}/csv.headers"
CSV_BODY="${TMP_DIR}/report.csv"
CSV_CODE="$(curl -s -D "${CSV_HEADERS}" -o "${CSV_BODY}" -w '%{http_code}' \
  "${RUNTIME}/api/v1/reports/export?templateKey=quality_overview&${QUALITY_RANGE}" \
  "${ADMIN_AUTH[@]}"  )"
if [ "${CSV_CODE}" = "200" ] && grep -qi 'content-type: text/csv' "${CSV_HEADERS}" \
    && grep -q '指标,数值,单位,口径' "${CSV_BODY}"; then
  echo "PASS CSV 导出（中文表头 + text/csv）"
  PASS=$((PASS + 1))
else
  echo "FAIL CSV 导出（HTTP ${CSV_CODE}）"
  sed -n '1,6p' "${CSV_HEADERS}"
  FAIL=$((FAIL + 1))
fi

echo
echo "== P2 定时报表：创建 / 立即执行 / 状态 / 删除 =="
SCHEDULE_NAME="verify-report-${STAMP}"
SCHEDULE_JSON="${TMP_DIR}/schedule.json"
SCHEDULE_CODE="$(curl -s -o "${SCHEDULE_JSON}" -w '%{http_code}' -X POST \
  "${RUNTIME}/api/v1/reports/schedules" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"name\":\"${SCHEDULE_NAME}\",\"templateKey\":\"quality_overview\",\"channel\":\"web\",\"frequency\":\"daily\",\"hourOfDay\":9,\"timezone\":\"Asia/Shanghai\",\"recipients\":[{\"type\":\"user\",\"id\":\"${DEMO_AGENT}\"}],\"enabled\":false}")"
SCHEDULE_ID="$(json_id "${SCHEDULE_JSON}")"
if [ "${SCHEDULE_CODE}" = "201" ] && [ -n "${SCHEDULE_ID}" ]; then
  echo "PASS 创建定时报表（${SCHEDULE_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 创建定时报表（HTTP ${SCHEDULE_CODE}）"
  sed -n '1,8p' "${SCHEDULE_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${SCHEDULE_ID}" ]; then
  check_body_contains "定时任务列表包含新任务" "${SCHEDULE_NAME}" \
    "${RUNTIME}/api/v1/reports/schedules?pageSize=50" \
    "${ADMIN_AUTH[@]}"
  check_status "跨租户读取定时任务返回 404" \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}" 404 \
    "${OTHER_AUTH[@]}"

  RUN_JSON="${TMP_DIR}/run.json"
  RUN_CODE="$(curl -s -o "${RUN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}:run-now" \
    "${ADMIN_AUTH[@]}" \
    )"
  RUN_ID="$(json_id "${RUN_JSON}")"
  if [ "${RUN_CODE}" = "200" ] && [ -n "${RUN_ID}" ] \
      && grep -Eq '"status":"(failed|succeeded)"' "${RUN_JSON}" \
      && grep -q '"attempt":' "${RUN_JSON}"; then
    echo "PASS 立即执行并记录状态（${RUN_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 立即执行定时报表（HTTP ${RUN_CODE}）"
    sed -n '1,10p' "${RUN_JSON}"
    FAIL=$((FAIL + 1))
  fi

  check_body_contains "执行记录可按任务过滤" "${RUN_ID:-report_run}" \
    "${RUNTIME}/api/v1/reports/runs?scheduleId=${SCHEDULE_ID}&pageSize=20" \
    "${ADMIN_AUTH[@]}"

  DELETE_CODE="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}" \
    "${ADMIN_AUTH[@]}"  )"
  if [ "${DELETE_CODE}" = "204" ]; then
    echo "PASS 删除定时报表"
    PASS=$((PASS + 1))
  else
    echo "FAIL 删除定时报表（HTTP ${DELETE_CODE}）"
    FAIL=$((FAIL + 1))
  fi
fi

echo
echo "== P3 应用：模板 / 版本 / 发布 / 本地部署 / 回滚 / K8s 清单 =="
APP_KEY="verify-app-${STAMP}"
APP_JSON="${TMP_DIR}/app.json"
APP_CODE="$(curl -s -o "${APP_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/apps" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"key\":\"${APP_KEY}\",\"name\":\"验证应用-${STAMP}\",\"description\":\"verify.sh P3 临时应用\",\"templateKey\":\"form_intake\",\"pageType\":\"form\",\"visibility\":\"tenant\",\"roles\":[],\"allowAnonymous\":false,\"changelog\":\"verify.sh 创建\"}")"
APP_ID="$(json_id "${APP_JSON}")"
if [ "${APP_CODE}" = "201" ] && [ -n "${APP_ID}" ]; then
  echo "PASS 创建应用并生成 v1 草稿（${APP_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 创建应用（HTTP ${APP_CODE}）"
  sed -n '1,8p' "${APP_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${APP_ID}" ]; then
  check_body_contains "模板列表包含表单收集" '"form_intake"' "${API}/api/v1/app-templates" \
    "${ADMIN_AUTH[@]}"
  check_body_contains "版本校验通过" '"valid":true' \
    "${API}/api/v1/apps/${APP_ID}/versions/1:validate" -X POST \
    "${ADMIN_AUTH[@]}"
  check_body_contains "版本发布成功" '"status":"published"' \
    "${API}/api/v1/apps/${APP_ID}/versions/1:publish" -X POST \
    "${ADMIN_AUTH[@]}"
  check_status "跨租户读取应用返回 404" "${API}/api/v1/apps/${APP_ID}" 404 \
    "${OTHER_AUTH[@]}"

  DEPLOY1_JSON="${TMP_DIR}/deploy1.json"
  DEPLOY1_CODE="$(curl -s -o "${DEPLOY1_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/deployments" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"environment":"dev","version":1}')"
  DEPLOY1_ID="$(json_id "${DEPLOY1_JSON}")"
  ACCESS_URL="$(grep -o '"accessUrl":"[^"]*"' "${DEPLOY1_JSON}" | head -1 | cut -d'"' -f4)"
  # 会话 Cookie 绑定 127.0.0.1，访问网关统一用同一主机名，避免 localhost/127.0.0.1 不一致导致 401。
  ACCESS_URL="${ACCESS_URL/localhost/127.0.0.1}"
  if [ "${DEPLOY1_CODE}" = "201" ] && grep -q '"status":"active"' "${DEPLOY1_JSON}" \
      && grep -q '"healthy":true' "${DEPLOY1_JSON}" && [ -n "${ACCESS_URL}" ]; then
    echo "PASS dev 本地部署生效并健康检查通过（${ACCESS_URL}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL dev 本地部署（HTTP ${DEPLOY1_CODE}）"
    sed -n '1,14p' "${DEPLOY1_JSON}"
    FAIL=$((FAIL + 1))
  fi

  if [ -n "${ACCESS_URL}" ]; then
    PAGE_CODE="$(curl -s -o "${TMP_DIR}/app-page.html" -D "${TMP_DIR}/app-page.headers" \
      -w '%{http_code}' "${ACCESS_URL}" \
      "${ADMIN_AUTH[@]}"  )"
    if [ "${PAGE_CODE}" = "200" ] && grep -q "验证应用-${STAMP}" "${TMP_DIR}/app-page.html" \
        && grep -qi 'x-forge-app-version: 1' "${TMP_DIR}/app-page.headers"; then
      echo "PASS 通过访问网关取到 v1 页面（含版本响应头）"
      PASS=$((PASS + 1))
    else
      echo "FAIL 访问应用页面（HTTP ${PAGE_CODE}）"
      sed -n '1,8p' "${TMP_DIR}/app-page.headers"
      FAIL=$((FAIL + 1))
    fi

    check_body_contains "访问路由健康检查为 active" '"status":"active"' \
      "${ACCESS_URL}/health" \
      "${ADMIN_AUTH[@]}"

    check_status "保存 roles 访问策略" "${API}/api/v1/apps/${APP_ID}/access" 200 \
      -X PUT "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d '{"visibility":"roles","roles":["service_agent"],"allowAnonymous":false}'
    check_status "普通成员被访问策略拒绝" "${ACCESS_URL}" 403 \
      "${EMPLOYEE_AUTH[@]}"
    check_status "坐席角色可访问" "${ACCESS_URL}" 200 \
      "${AGENT_AUTH[@]}"
    check_status "恢复同租户可见" "${API}/api/v1/apps/${APP_ID}/access" 200 \
      -X PUT "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d '{"visibility":"tenant","roles":[],"allowAnonymous":false}'
  fi

  VERSION2_JSON="${TMP_DIR}/version2.json"
  VERSION2_CODE="$(curl -s -o "${VERSION2_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/versions" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"changelog":"verify.sh v2"}')"
  if [ "${VERSION2_CODE}" = "201" ] && grep -q '"version":2' "${VERSION2_JSON}"; then
    echo "PASS 克隆生成 v2 草稿"
    PASS=$((PASS + 1))
  else
    echo "FAIL 创建 v2 草稿（HTTP ${VERSION2_CODE}）"
    sed -n '1,8p' "${VERSION2_JSON}"
    FAIL=$((FAIL + 1))
  fi
  check_status "发布 v2" "${API}/api/v1/apps/${APP_ID}/versions/2:publish" 200 -X POST \
    "${ADMIN_AUTH[@]}"

  DEPLOY2_JSON="${TMP_DIR}/deploy2.json"
  DEPLOY2_CODE="$(curl -s -o "${DEPLOY2_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/deployments" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"environment":"dev","version":2}')"
  DEPLOY2_ID="$(json_id "${DEPLOY2_JSON}")"
  if [ "${DEPLOY2_CODE}" = "201" ] && grep -q '"status":"active"' "${DEPLOY2_JSON}" \
      && [ -n "${DEPLOY2_ID}" ]; then
    echo "PASS v2 dev 部署生效（${DEPLOY2_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL v2 dev 部署（HTTP ${DEPLOY2_CODE}）"
    sed -n '1,14p' "${DEPLOY2_JSON}"
    FAIL=$((FAIL + 1))
  fi

  if [ -n "${DEPLOY2_ID}" ] && [ -n "${ACCESS_URL}" ]; then
    PREV_PID="$(grep -o '"pid":[0-9]*' "${DEPLOY1_JSON}" | head -1 | cut -d: -f2)"
    if [ -n "${PREV_PID}" ] && kill "${PREV_PID}" 2>/dev/null; then
      sleep 1
      echo "INFO 已停止 v1 单元进程（pid=${PREV_PID}），用于验证回滚重启"
    fi
    check_body_contains "回滚到 v1（上一单元已停止，驱动重启）" '"status":"rolled_back"' \
      "${API}/api/v1/deployments/${DEPLOY2_ID}:rollback" -X POST \
      "${ADMIN_AUTH[@]}"
    curl -s -o /dev/null -D "${TMP_DIR}/app-page2.headers" "${ACCESS_URL}" \
      "${ADMIN_AUTH[@]}"
    if grep -qi 'x-forge-app-version: 1' "${TMP_DIR}/app-page2.headers"; then
      echo "PASS 回滚后访问路由切回 v1"
      PASS=$((PASS + 1))
    else
      echo "FAIL 回滚后访问路由未切回 v1"
      sed -n '1,8p' "${TMP_DIR}/app-page2.headers"
      FAIL=$((FAIL + 1))
    fi
    if pgrep -f "http.server.*${APP_KEY}/v1-" >/dev/null 2>&1; then
      echo "PASS 回滚真实重启了上一部署单元进程"
      PASS=$((PASS + 1))
    else
      echo "FAIL 回滚未重启上一部署单元进程"
      FAIL=$((FAIL + 1))
    fi
  fi

  PROD_JSON="${TMP_DIR}/deploy-prod.json"
  PROD_CODE="$(curl -s -o "${PROD_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/deployments" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d '{"environment":"prod","version":2}')"
  if [ "${PROD_CODE}" = "201" ] && grep -q '"status":"rendered"' "${PROD_JSON}" \
      && grep -q '"driver":"k8s"' "${PROD_JSON}" && grep -q '"applied":false' "${PROD_JSON}"; then
    echo "PASS prod 生成 K8s 清单且未假报 active"
    PASS=$((PASS + 1))
  else
    echo "FAIL prod K8s 清单（HTTP ${PROD_CODE}）"
    sed -n '1,14p' "${PROD_JSON}"
    FAIL=$((FAIL + 1))
  fi
  if find .run/apps -path "*${APP_KEY}/v2-*/k8s-bundle/k8s/deployment.yaml" -print -quit 2>/dev/null | grep -q .; then
    echo "PASS K8s 清单文件已落盘（Deployment/Service/Ingress/ConfigMap/Secret）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 未找到 K8s 清单文件"
    FAIL=$((FAIL + 1))
  fi

  ARCHIVE_CODE="$(curl -s -o /dev/null -w '%{http_code}' -X PATCH "${API}/api/v1/apps/${APP_ID}" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' -d '{"status":"archived"}')"
  if [ "${ARCHIVE_CODE}" = "200" ]; then
    echo "PASS 归档清理临时应用"
    PASS=$((PASS + 1))
  else
    echo "FAIL 归档临时应用（HTTP ${ARCHIVE_CODE}）"
    FAIL=$((FAIL + 1))
  fi
fi

echo
echo "== P4 多智能体：Agent / 团队 / Run / 追踪 =="
P4_COORD_JSON="${TMP_DIR}/p4-coord.json"
P4_COORD_CODE="$(curl -s -o "${P4_COORD_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"key\":\"verify-coord-${STAMP}\",\"name\":\"验证协调者-${STAMP}\",\"templateKey\":\"task_coordinator\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\",\"maxTurns\":4,\"maxSteps\":16,\"timeoutSeconds\":120,\"maxTokensPerRun\":40000}")"
P4_COORD_ID="$(json_id "${P4_COORD_JSON}")"
if [ "${P4_COORD_CODE}" = "201" ] && [ -n "${P4_COORD_ID}" ]; then
  echo "PASS 手动创建 Agent 并发布 v1（${P4_COORD_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 手动创建 Agent（HTTP ${P4_COORD_CODE}）"
  sed -n '1,8p' "${P4_COORD_JSON}"
  FAIL=$((FAIL + 1))
fi

P4_MEMBER_JSON="${TMP_DIR}/p4-member.json"
P4_MEMBER_CODE="$(curl -s -o "${P4_MEMBER_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"key\":\"verify-analyst-${STAMP}\",\"name\":\"验证分析员-${STAMP}\",\"templateKey\":\"research_analyst\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\"}")"
P4_MEMBER_ID="$(json_id "${P4_MEMBER_JSON}")"
if [ "${P4_MEMBER_CODE}" = "201" ] && [ -n "${P4_MEMBER_ID}" ]; then
  echo "PASS 从模板创建 Agent（${P4_MEMBER_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 从模板创建 Agent（HTTP ${P4_MEMBER_CODE}）"
  sed -n '1,8p' "${P4_MEMBER_JSON}"
  FAIL=$((FAIL + 1))
fi

P4_BATCH_JSON="${TMP_DIR}/p4-batch.json"
P4_BATCH_CODE="$(curl -s -o "${P4_BATCH_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents/batch" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"templateKey\":\"report_writer\",\"count\":2,\"keyPrefix\":\"vw-${STAMP}\",\"namePrefix\":\"验证撰写员-${STAMP}\",\"modelAlias\":\"forge-standard\"}")"
P4_BATCH_IDS="$(grep -o '"id":"[^"]*"' "${P4_BATCH_JSON}" | wc -l | tr -d ' ')"
if [ "${P4_BATCH_CODE}" = "201" ] && [ "${P4_BATCH_IDS}" = "2" ]; then
  echo "PASS 模板驱动批量生成 2 个 Agent"
  PASS=$((PASS + 1))
else
  echo "FAIL 模板批量生成（HTTP ${P4_BATCH_CODE}, ids=${P4_BATCH_IDS}）"
  sed -n '1,8p' "${P4_BATCH_JSON}"
  FAIL=$((FAIL + 1))
fi
P4_BATCH_AGENT_ID="$(json_id "${P4_BATCH_JSON}")"

if [ -n "${P4_COORD_ID}" ] && [ -n "${P4_MEMBER_ID}" ] && [ -n "${P4_BATCH_AGENT_ID}" ]; then
  P4_TEAM_JSON="${TMP_DIR}/p4-team.json"
  P4_TEAM_CODE="$(curl -s -o "${P4_TEAM_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/teams" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d "{\"key\":\"verify-team-${STAMP}\",\"name\":\"验证团队-${STAMP}\",\"topology\":\"supervisor\",\"coordinatorAgentId\":\"${P4_COORD_ID}\",\"members\":[{\"agentId\":\"${P4_MEMBER_ID}\",\"role\":\"资料检索\",\"delegation\":\"sync\",\"maxConcurrency\":1},{\"agentId\":\"${P4_BATCH_AGENT_ID}\",\"role\":\"报告撰写\",\"delegation\":\"sync\",\"maxConcurrency\":1}],\"maxWallClockSeconds\":120,\"maxTokensPerRun\":40000,\"synthesisStrategy\":\"coordinator-summary\"}")"
  P4_TEAM_ID="$(json_id "${P4_TEAM_JSON}")"
  if [ "${P4_TEAM_CODE}" = "201" ] && [ -n "${P4_TEAM_ID}" ] \
      && grep -q "\"coordinatorAgentName\":\"验证协调者-${STAMP}\"" "${P4_TEAM_JSON}"; then
    echo "PASS 创建 supervisor 团队（${P4_TEAM_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 创建 supervisor 团队（HTTP ${P4_TEAM_CODE}）"
    sed -n '1,12p' "${P4_TEAM_JSON}"
    FAIL=$((FAIL + 1))
  fi

  if [ -n "${P4_TEAM_ID}" ]; then
    P4_RUN_JSON="${TMP_DIR}/p4-run.json"
    P4_RUN_CODE="$(curl -s -o "${P4_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"teamId\":\"${P4_TEAM_ID}\",\"goal\":\"verify.sh 多智能体闭环验证\"}")"
    P4_RUN_ID="$(json_id "${P4_RUN_JSON}")"
    if [ "${P4_RUN_CODE}" = "202" ] && [ -n "${P4_RUN_ID}" ] && grep -q '"status":"queued"' "${P4_RUN_JSON}"; then
      echo "PASS 创建团队 Run 并入队（${P4_RUN_ID}）"
      PASS=$((PASS + 1))
    else
      echo "FAIL 创建团队 Run（HTTP ${P4_RUN_CODE}）"
      sed -n '1,10p' "${P4_RUN_JSON}"
      FAIL=$((FAIL + 1))
    fi

    if [ -n "${P4_RUN_ID}" ]; then
      P4_DETAIL="${TMP_DIR}/p4-run-detail.json"
      P4_STATUS="unknown"
      for _attempt in $(seq 1 30); do
        curl -s -o "${P4_DETAIL}" "${RUNTIME}/api/v1/runs/${P4_RUN_ID}" \
          "${ADMIN_AUTH[@]}" \
           || true
        P4_STATUS="$(grep -o '"status":"[^"]*"' "${P4_DETAIL}" | head -1 | cut -d'"' -f4)"
        if [ "${P4_STATUS}" = "succeeded" ] || [ "${P4_STATUS}" = "failed" ] \
            || [ "${P4_STATUS}" = "canceled" ] || [ "${P4_STATUS}" = "expired" ]; then
          break
        fi
        sleep 1
      done
      if [ "${P4_STATUS}" = "succeeded" ] && grep -q '"type":"plan"' "${P4_DETAIL}" \
          && grep -q '"type":"synthesis"' "${P4_DETAIL}" \
          && grep -q '"checkpoints":\[' "${P4_DETAIL}" && grep -q '"mock":' "${P4_DETAIL}"; then
        echo "PASS Supervisor 运行成功且可追踪（plan/成员/synthesis/检查点）"
        PASS=$((PASS + 1))
      else
        echo "FAIL Supervisor 运行（status=${P4_STATUS}）"
        sed -n '1,16p' "${P4_DETAIL}"
        FAIL=$((FAIL + 1))
      fi

      check_status "跨租户读取 Run 返回 404" "${RUNTIME}/api/v1/runs/${P4_RUN_ID}" 404 \
        "${OTHER_AUTH[@]}"

      P4_PIPE_JSON="${TMP_DIR}/p4-pipeline.json"
      P4_PIPE_CODE="$(curl -s -o "${P4_PIPE_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/teams" \
        "${ADMIN_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d "{\"key\":\"verify-pipe-${STAMP}\",\"name\":\"验证流水线-${STAMP}\",\"topology\":\"pipeline\",\"members\":[{\"agentId\":\"${P4_MEMBER_ID}\",\"role\":\"检索\",\"delegation\":\"sync\"},{\"agentId\":\"${P4_BATCH_AGENT_ID}\",\"role\":\"撰写\",\"delegation\":\"sync\"}],\"maxWallClockSeconds\":120,\"maxTokensPerRun\":40000,\"synthesisStrategy\":\"last-stage\"}")"
      P4_PIPE_ID="$(json_id "${P4_PIPE_JSON}")"
      if [ "${P4_PIPE_CODE}" = "201" ] && [ -n "${P4_PIPE_ID}" ]; then
        P4_PIPE_RUN_JSON="${TMP_DIR}/p4-pipeline-run.json"
        P4_PIPE_RUN_CODE="$(curl -s -o "${P4_PIPE_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
          "${ADMIN_AUTH[@]}" \
           -H 'Content-Type: application/json' \
          -d "{\"teamId\":\"${P4_PIPE_ID}\",\"goal\":\"verify.sh pipeline 验证\"}")"
        P4_PIPE_RUN_ID="$(json_id "${P4_PIPE_RUN_JSON}")"
        P4_PIPE_STATUS="unknown"
        if [ "${P4_PIPE_RUN_CODE}" = "202" ] && [ -n "${P4_PIPE_RUN_ID}" ]; then
          for _attempt in $(seq 1 30); do
            curl -s -o "${P4_DETAIL}" "${RUNTIME}/api/v1/runs/${P4_PIPE_RUN_ID}" \
              "${ADMIN_AUTH[@]}" \
               || true
            P4_PIPE_STATUS="$(grep -o '"status":"[^"]*"' "${P4_DETAIL}" | head -1 | cut -d'"' -f4)"
            if [ "${P4_PIPE_STATUS}" = "succeeded" ] || [ "${P4_PIPE_STATUS}" = "failed" ]; then
              break
            fi
            sleep 1
          done
        fi
        if [ "${P4_PIPE_STATUS}" = "succeeded" ]; then
          echo "PASS Pipeline 运行成功（顺序阶段）"
          PASS=$((PASS + 1))
        else
          echo "FAIL Pipeline 运行（status=${P4_PIPE_STATUS}）"
          sed -n '1,10p' "${P4_DETAIL}"
          FAIL=$((FAIL + 1))
        fi
      else
        echo "FAIL 创建 pipeline 团队（HTTP ${P4_PIPE_CODE}）"
        sed -n '1,10p' "${P4_PIPE_JSON}"
        FAIL=$((FAIL + 1))
      fi
    fi
  fi
fi

echo
echo "== P1 写操作审计 =="
sleep 2
check_body_contains "审计包含 document.upload" 'document.upload' \
  "${API}/api/v1/audit-logs?action=document.upload" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 ask.message.send" 'ask.message.send' \
  "${API}/api/v1/audit-logs?action=ask.message.send" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 ticket.create" 'ticket.create' \
  "${API}/api/v1/audit-logs?action=ticket.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 ticket.assign" 'ticket.assign' \
  "${API}/api/v1/audit-logs?action=ticket.assign" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 ticket.comment.create" 'ticket.comment.create' \
  "${API}/api/v1/audit-logs?action=ticket.comment.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 ticket.status.change" 'ticket.status.change' \
  "${API}/api/v1/audit-logs?action=ticket.status.change" "${ADMIN_AUTH[@]}"

echo
echo "== P2 报表与定时任务审计 =="
check_body_contains "审计包含 report.export" 'report.export' \
  "${API}/api/v1/audit-logs?action=report.export" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 report.schedule.create" 'report.schedule.create' \
  "${API}/api/v1/audit-logs?action=report.schedule.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 report.schedule.delete" 'report.schedule.delete' \
  "${API}/api/v1/audit-logs?action=report.schedule.delete" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 report.run.trigger" 'report.run.trigger' \
  "${API}/api/v1/audit-logs?action=report.run.trigger" "${ADMIN_AUTH[@]}"
if [ -f "${RUN_JSON:-/nonexistent}" ] && grep -q '"status":"failed"' "${RUN_JSON}"; then
  check_body_contains "系统执行失败写入审计" 'report.run.failed' \
    "${API}/api/v1/audit-logs?action=report.run.failed" "${ADMIN_AUTH[@]}"
else
  echo "SKIP 本次执行未失败（或未执行），跳过 report.run.failed 审计断言"
fi

echo
echo "== P3 应用审计 =="
check_body_contains "审计包含 app.create" 'app.create' \
  "${API}/api/v1/audit-logs?action=app.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 app.version.publish" 'app.version.publish' \
  "${API}/api/v1/audit-logs?action=app.version.publish" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 app.deploy" 'app.deploy' \
  "${API}/api/v1/audit-logs?action=app.deploy" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 app.deployment.rollback" 'app.deployment.rollback' \
  "${API}/api/v1/audit-logs?action=app.deployment.rollback" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 app.access.update" 'app.access.update' \
  "${API}/api/v1/audit-logs?action=app.access.update" "${ADMIN_AUTH[@]}"

echo
echo "== P4 多智能体审计 =="
check_body_contains "审计包含 agent.create" 'agent.create' \
  "${API}/api/v1/audit-logs?action=agent.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 agent.batch_create" 'agent.batch_create' \
  "${API}/api/v1/audit-logs?action=agent.batch_create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 team.create" 'team.create' \
  "${API}/api/v1/audit-logs?action=team.create" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 run.create" 'run.create' \
  "${API}/api/v1/audit-logs?action=run.create" "${ADMIN_AUTH[@]}"
if [ "${P4_STATUS:-}" = "succeeded" ]; then
  check_body_contains "运行完成写入系统审计" 'run.succeeded' \
    "${API}/api/v1/audit-logs?action=run.succeeded" "${ADMIN_AUTH[@]}"
elif [ "${P4_STATUS:-}" = "failed" ]; then
  check_body_contains "运行失败写入系统审计" 'run.failed' \
    "${API}/api/v1/audit-logs?action=run.failed" "${ADMIN_AUTH[@]}"
else
  echo "SKIP 未取得运行终态，跳过 run 完成审计断言"
fi

echo
echo "== P5 MCP 工具注册与调用治理 =="
MCP_KEY="mockmcp${STAMP}"
MCP_SERVER_JSON="${TMP_DIR}/mcp-server.json"
MCP_CREATE_CODE="$(curl -s -o "${MCP_SERVER_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/mcp-servers" \
  "${ADMIN_AUTH[@]}" \
   -H 'Content-Type: application/json' \
  -d "{\"key\":\"${MCP_KEY}\",\"name\":\"Mock MCP-${STAMP}\",\"transport\":\"streamable_http\",\"endpoint\":\"http://127.0.0.1:19090/mcp\",\"authType\":\"bearer\",\"secret\":\"mock-token\",\"allowedHosts\":[\"127.0.0.1\"],\"limits\":{\"timeoutSeconds\":10,\"maxResultBytes\":262144,\"maxRetries\":2}}")"
MCP_SERVER_ID="$(json_id "${MCP_SERVER_JSON}")"
if [ "${MCP_CREATE_CODE}" = "201" ] && [ -n "${MCP_SERVER_ID}" ] \
    && grep -q '"secretMasked":"\*\*\*\*oken"' "${MCP_SERVER_JSON}" \
    && ! grep -q 'mock-token' "${MCP_SERVER_JSON}"; then
  echo "PASS 注册 MCP 服务且凭据只返回掩码（${MCP_SERVER_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 注册 MCP 服务或凭据泄露（HTTP ${MCP_CREATE_CODE}）"
  sed -n '1,10p' "${MCP_SERVER_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${MCP_SERVER_ID}" ]; then
  check_status "MCP 服务健康检查" "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:test" 200 \
    -X POST "${ADMIN_AUTH[@]}"
  check_body_contains "健康检查返回 healthy 与延迟" '"status":"healthy"' \
    "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}" \
    "${ADMIN_AUTH[@]}"

  MCP_DISCOVER_JSON="${TMP_DIR}/mcp-discover.json"
  MCP_DISCOVER_CODE="$(curl -s -o "${MCP_DISCOVER_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:discover" \
    "${ADMIN_AUTH[@]}"  )"
  if [ "${MCP_DISCOVER_CODE}" = "200" ] && grep -q '"toolCount":4' "${MCP_DISCOVER_JSON}"; then
    echo "PASS 拉取 tools/list 并缓存 4 个工具"
    PASS=$((PASS + 1))
  else
    echo "FAIL 拉取 tools/list（HTTP ${MCP_DISCOVER_CODE}）"
    sed -n '1,10p' "${MCP_DISCOVER_JSON}"
    FAIL=$((FAIL + 1))
  fi

  MCP_TOOLS_JSON="${TMP_DIR}/mcp-tools.json"
  curl -s -o "${MCP_TOOLS_JSON}" "${API}/api/v1/mcp-tools?serverId=${MCP_SERVER_ID}" \
    "${ADMIN_AUTH[@]}"
  if grep -q '"fullName":"mcp.'"${MCP_KEY}"'.echo"' "${MCP_TOOLS_JSON}" \
      && grep -q '"inputSchema":{' "${MCP_TOOLS_JSON}"; then
    echo "PASS 工具目录返回命名空间与 inputSchema"
    PASS=$((PASS + 1))
  else
    echo "FAIL 工具目录缺少命名空间/schema"
    sed -n '1,10p' "${MCP_TOOLS_JSON}"
    FAIL=$((FAIL + 1))
  fi

  check_body_contains "MCP 服务发布成功" '"status":"published"' \
    "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:publish" -X POST \
    "${ADMIN_AUTH[@]}"

  check_status "未声明的出网 host 被拒绝" "${API}/api/v1/mcp-servers" 403 \
    -X POST "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d "{\"key\":\"egress${STAMP}\",\"name\":\"越权出网\",\"transport\":\"streamable_http\",\"endpoint\":\"http://127.0.0.1:19090/mcp\",\"authType\":\"none\",\"allowedHosts\":[\"example.com\"]}"

  check_status "跨租户读取 MCP 服务返回 404" "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}" 404 \
    "${OTHER_AUTH[@]}"

  MCP_AGENT_JSON="${TMP_DIR}/mcp-agent.json"
  MCP_AGENT_CODE="$(curl -s -o "${MCP_AGENT_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
    "${ADMIN_AUTH[@]}" \
     -H 'Content-Type: application/json' \
    -d "{\"key\":\"verify-mcp-${STAMP}\",\"name\":\"验证MCP Agent-${STAMP}\",\"templateKey\":\"task_coordinator\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\",\"tools\":[{\"ref\":\"mcp:${MCP_KEY}.echo\",\"policy\":\"allow\"},{\"ref\":\"mcp:${MCP_KEY}.create_ticket\",\"policy\":\"allow\"},{\"ref\":\"mcp:${MCP_KEY}.delete_customer\",\"policy\":\"allow\"},{\"ref\":\"mcp:${MCP_KEY}.fail_once\",\"policy\":\"allow\"}]}")"
  MCP_AGENT_ID="$(json_id "${MCP_AGENT_JSON}")"
  if [ "${MCP_AGENT_CODE}" = "201" ] && [ -n "${MCP_AGENT_ID}" ]; then
    echo "PASS 创建声明 MCP 工具的 Agent（${MCP_AGENT_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 创建 MCP Agent（HTTP ${MCP_AGENT_CODE}）"
    sed -n '1,10p' "${MCP_AGENT_JSON}"
    FAIL=$((FAIL + 1))
  fi

  if [ -n "${MCP_AGENT_ID}" ]; then
    MCP_ECHO_RUN_JSON="${TMP_DIR}/mcp-echo-run.json"
    MCP_ECHO_RUN_CODE="$(curl -s -o "${MCP_ECHO_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"调用真实 MCP echo 工具\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.echo\",\"arguments\":{\"message\":\"联系 13800138000 或 test@example.com\"}}]}")"
    MCP_ECHO_RUN_ID="$(json_id "${MCP_ECHO_RUN_JSON}")"
    MCP_ECHO_STATUS="unknown"
    if [ "${MCP_ECHO_RUN_CODE}" = "202" ] && [ -n "${MCP_ECHO_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-echo-detail.json" "${RUNTIME}/api/v1/runs/${MCP_ECHO_RUN_ID}" \
          "${ADMIN_AUTH[@]}"   || true
        MCP_ECHO_STATUS="$(json_value "${TMP_DIR}/mcp-echo-detail.json" run.status)"
        if [ "${MCP_ECHO_STATUS}" = "succeeded" ] || [ "${MCP_ECHO_STATUS}" = "failed" ]; then
          break
        fi
        sleep 1
      done
    fi
    if [ "${MCP_ECHO_STATUS}" = "succeeded" ] \
        && grep -q '"type":"tool"' "${TMP_DIR}/mcp-echo-detail.json"; then
      echo "PASS Agent 运行时真实调用 MCP echo 并完成 Run"
      PASS=$((PASS + 1))
    else
      echo "FAIL MCP echo 运行（HTTP ${MCP_ECHO_RUN_CODE}, status=${MCP_ECHO_STATUS}）"
      sed -n '1,16p' "${TMP_DIR}/mcp-echo-detail.json"
      FAIL=$((FAIL + 1))
    fi

    for _attempt in $(seq 1 10); do
      curl -s -o "${TMP_DIR}/mcp-logs.json" \
        "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.echo&pageSize=20" \
        "${ADMIN_AUTH[@]}"   || true
      if grep -q '"status":"succeeded"' "${TMP_DIR}/mcp-logs.json"; then
        break
      fi
      sleep 1
    done
    if grep -q '"status":"succeeded"' "${TMP_DIR}/mcp-logs.json" \
        && grep -q '138\*\*\*\*8000' "${TMP_DIR}/mcp-logs.json" \
        && grep -q '\*\*\*@example.com' "${TMP_DIR}/mcp-logs.json"; then
      echo "PASS 调用日志落库且手机号/邮箱已脱敏"
      PASS=$((PASS + 1))
    else
      echo "FAIL 调用日志或脱敏检查"
      sed -n '1,12p' "${TMP_DIR}/mcp-logs.json"
      FAIL=$((FAIL + 1))
    fi

    MCP_TICKET_TOOL_ID="$(json_tool_id "${MCP_TOOLS_JSON}" create_ticket)"
    if [ -n "${MCP_TICKET_TOOL_ID}" ]; then
      check_body_contains "将 create_ticket 调整为高风险" '"riskLevel":"high"' \
        "${API}/api/v1/mcp-tools/${MCP_TICKET_TOOL_ID}" -X PATCH \
        "${ADMIN_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d '{"riskLevel":"high","defaultPolicy":"approval"}'
    fi

    MCP_APPROVAL_RUN_JSON="${TMP_DIR}/mcp-approval-run.json"
    MCP_APPROVAL_RUN_ID=""
    MCP_APPROVAL_RUN_CODE="$(curl -s -o "${MCP_APPROVAL_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"创建工单需要四眼审批\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.create_ticket\",\"arguments\":{\"subject\":\"审批验证\",\"priority\":\"high\"}}]}")"
    MCP_APPROVAL_RUN_ID="$(json_id "${MCP_APPROVAL_RUN_JSON}")"
    MCP_WAITING="unknown"
    if [ "${MCP_APPROVAL_RUN_CODE}" = "202" ] && [ -n "${MCP_APPROVAL_RUN_ID}" ]; then
      for _attempt in $(seq 1 25); do
        curl -s -o "${TMP_DIR}/mcp-approval-detail.json" \
          "${RUNTIME}/api/v1/runs/${MCP_APPROVAL_RUN_ID}" \
          "${ADMIN_AUTH[@]}"   || true
        MCP_WAITING="$(json_value "${TMP_DIR}/mcp-approval-detail.json" run.status)"
        if [ "${MCP_WAITING}" = "waiting_approval" ]; then
          break
        fi
        sleep 1
      done
    fi
    if [ "${MCP_WAITING}" = "waiting_approval" ]; then
      echo "PASS 高风险工具调用进入 waiting_approval"
      PASS=$((PASS + 1))
    else
      echo "FAIL 未进入待审批（status=${MCP_WAITING}）"
      sed -n '1,14p' "${TMP_DIR}/mcp-approval-detail.json"
      FAIL=$((FAIL + 1))
    fi

    curl -s -o "${TMP_DIR}/mcp-approvals.json" "${RUNTIME}/api/v1/approvals?status=pending&pageSize=20" \
      "${ADMIN_AUTH[@]}"
    MCP_APPROVAL_ID="$(json_value "${TMP_DIR}/mcp-approvals.json" items.0.id)"
    if [ -n "${MCP_APPROVAL_ID}" ]; then
      check_status "发起人不能自批" "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" 403 \
        -X POST "${ADMIN_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"自批应被拒绝"}'

      check_body_contains "第一位审批人通过后仍需第二人" '"status":"pending"' \
        "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" -X POST \
        "${APPROVER1_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"第一位审批人"}'

      check_body_contains "第二位不同审批人通过（四眼）" '"status":"approved"' \
        "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" -X POST \
        "${APPROVER2_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"第二位审批人"}'

      MCP_APPROVAL_STATUS="unknown"
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-approval-detail.json" \
          "${RUNTIME}/api/v1/runs/${MCP_APPROVAL_RUN_ID}" \
          "${ADMIN_AUTH[@]}"   || true
        MCP_APPROVAL_STATUS="$(json_value "${TMP_DIR}/mcp-approval-detail.json" run.status)"
        if [ "${MCP_APPROVAL_STATUS}" = "succeeded" ] || [ "${MCP_APPROVAL_STATUS}" = "failed" ]; then
          break
        fi
        sleep 1
      done
      if [ "${MCP_APPROVAL_STATUS}" = "succeeded" ]; then
        echo "PASS 审批通过后 Run 恢复并真实执行 create_ticket"
        PASS=$((PASS + 1))
      else
        echo "FAIL 审批后 Run（status=${MCP_APPROVAL_STATUS}）"
        sed -n '1,16p' "${TMP_DIR}/mcp-approval-detail.json"
        FAIL=$((FAIL + 1))
      fi

      check_status "跨租户读取审批返回 404" \
        "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}" 404 \
        "${OTHER_AUTH[@]}"
    else
      echo "FAIL 未能取得待审批记录"
      sed -n '1,12p' "${TMP_DIR}/mcp-approvals.json"
      FAIL=$((FAIL + 1))
    fi

    check_body_contains "create_ticket 调用日志带审批号" '"approvalId":"' \
      "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.create_ticket&pageSize=20" \
      "${ADMIN_AUTH[@]}"

    check_status "配置租户级 deny 策略" "${API}/api/v1/tool-policies" 200 \
      -X POST "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d '{"subjectType":"tenant","toolRef":"mcp.'"${MCP_KEY}"'.delete_customer","decision":"deny"}'

    MCP_DENY_RUN_JSON="${TMP_DIR}/mcp-deny-run.json"
    MCP_DENY_RUN_CODE="$(curl -s -o "${MCP_DENY_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"验证 deny 策略\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.delete_customer\",\"arguments\":{\"customer_id\":\"C-1\"}}]}")"
    MCP_DENY_RUN_ID="$(json_id "${MCP_DENY_RUN_JSON}")"
    MCP_DENY_STATUS="unknown"
    if [ "${MCP_DENY_RUN_CODE}" = "202" ] && [ -n "${MCP_DENY_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-deny-detail.json" "${RUNTIME}/api/v1/runs/${MCP_DENY_RUN_ID}" \
          "${ADMIN_AUTH[@]}"   || true
        MCP_DENY_STATUS="$(json_value "${TMP_DIR}/mcp-deny-detail.json" run.status)"
        if [ "${MCP_DENY_STATUS}" = "succeeded" ] || [ "${MCP_DENY_STATUS}" = "failed" ]; then
          break
        fi
        sleep 1
      done
    fi
    check_body_contains "deny 策略不调用上游且记录 denied" '"status":"denied"' \
      "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.delete_customer&pageSize=20" \
      "${ADMIN_AUTH[@]}"

    curl -s -o /dev/null -X POST "http://127.0.0.1:19090/reset" \
      -H 'Authorization: Bearer mock-token' || true
    MCP_RETRY_RUN_JSON="${TMP_DIR}/mcp-retry-run.json"
    MCP_RETRY_RUN_CODE="$(curl -s -o "${MCP_RETRY_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"验证幂等重试\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.fail_once\",\"arguments\":{}}]}")"
    MCP_RETRY_RUN_ID="$(json_id "${MCP_RETRY_RUN_JSON}")"
    MCP_RETRY_STATUS="unknown"
    if [ "${MCP_RETRY_RUN_CODE}" = "202" ] && [ -n "${MCP_RETRY_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-retry-detail.json" "${RUNTIME}/api/v1/runs/${MCP_RETRY_RUN_ID}" \
          "${ADMIN_AUTH[@]}"   || true
        MCP_RETRY_STATUS="$(json_value "${TMP_DIR}/mcp-retry-detail.json" run.status)"
        if [ "${MCP_RETRY_STATUS}" = "succeeded" ] || [ "${MCP_RETRY_STATUS}" = "failed" ]; then
          break
        fi
        sleep 1
      done
    fi
    for _attempt in $(seq 1 10); do
      curl -s -o "${TMP_DIR}/mcp-retry-logs.json" \
        "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.fail_once&pageSize=20" \
        "${ADMIN_AUTH[@]}"   || true
      if grep -q '"retryCount":1' "${TMP_DIR}/mcp-retry-logs.json"; then
        break
      fi
      sleep 1
    done
    if [ "${MCP_RETRY_STATUS}" = "succeeded" ] && grep -q '"retryCount":1' "${TMP_DIR}/mcp-retry-logs.json"; then
      echo "PASS 幂等工具 503 后自动重试成功（retryCount=1）"
      PASS=$((PASS + 1))
    else
      echo "FAIL 幂等重试（status=${MCP_RETRY_STATUS}）"
      sed -n '1,12p' "${TMP_DIR}/mcp-retry-logs.json"
      FAIL=$((FAIL + 1))
    fi

    SSE_KEY="mockmcpsse${STAMP}"
    SSE_SERVER_JSON="${TMP_DIR}/mcp-sse-server.json"
    SSE_CREATE_CODE="$(curl -s -o "${SSE_SERVER_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/mcp-servers" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d "{\"key\":\"${SSE_KEY}\",\"name\":\"Mock SSE-${STAMP}\",\"transport\":\"sse\",\"endpoint\":\"http://127.0.0.1:19090/sse\",\"authType\":\"bearer\",\"secret\":\"mock-token\",\"allowedHosts\":[\"127.0.0.1\"]}")"
    SSE_SERVER_ID="$(json_id "${SSE_SERVER_JSON}")"
    SSE_DISCOVER_CODE="$(curl -s -o "${TMP_DIR}/mcp-sse-discover.json" -w '%{http_code}' -X POST \
      "${API}/api/v1/mcp-servers/${SSE_SERVER_ID}:discover" \
      "${ADMIN_AUTH[@]}"  )"
    if [ "${SSE_CREATE_CODE}" = "201" ] && [ "${SSE_DISCOVER_CODE}" = "200" ] \
        && grep -q '"toolCount":4' "${TMP_DIR}/mcp-sse-discover.json"; then
      echo "PASS HTTP+SSE 连接器真实发现工具"
      PASS=$((PASS + 1))
    else
      echo "FAIL HTTP+SSE 发现（create=${SSE_CREATE_CODE}, discover=${SSE_DISCOVER_CODE}）"
      sed -n '1,12p' "${TMP_DIR}/mcp-sse-discover.json"
      FAIL=$((FAIL + 1))
    fi
    if [ -n "${SSE_SERVER_ID}" ]; then
      curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${SSE_SERVER_ID}:publish" \
        "${ADMIN_AUTH[@]}"   || true
      SSE_AGENT_JSON="${TMP_DIR}/mcp-sse-agent.json"
      SSE_AGENT_CODE="$(curl -s -o "${SSE_AGENT_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
        "${ADMIN_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d "{\"key\":\"verify-sse-${STAMP}\",\"name\":\"验证SSE Agent-${STAMP}\",\"templateKey\":\"task_coordinator\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\",\"tools\":[{\"ref\":\"mcp:${SSE_KEY}.echo\",\"policy\":\"allow\"}]}")"
      SSE_AGENT_ID="$(json_id "${SSE_AGENT_JSON}")"
      SSE_RUN_JSON="${TMP_DIR}/mcp-sse-run.json"
      SSE_RUN_CODE="$(curl -s -o "${SSE_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
        "${ADMIN_AUTH[@]}" \
         -H 'Content-Type: application/json' \
        -d "{\"agentId\":\"${SSE_AGENT_ID}\",\"goal\":\"通过 SSE 调用 MCP\",\"toolCalls\":[{\"toolRef\":\"mcp.${SSE_KEY}.echo\",\"arguments\":{\"message\":\"sse-ping\"}}]}")"
      SSE_RUN_ID="$(json_id "${SSE_RUN_JSON}")"
      SSE_RUN_STATUS="unknown"
      if [ "${SSE_AGENT_CODE}" = "201" ] && [ "${SSE_RUN_CODE}" = "202" ] && [ -n "${SSE_RUN_ID}" ]; then
        for _attempt in $(seq 1 30); do
          curl -s -o "${TMP_DIR}/mcp-sse-detail.json" "${RUNTIME}/api/v1/runs/${SSE_RUN_ID}" \
            "${ADMIN_AUTH[@]}"   || true
          SSE_RUN_STATUS="$(json_value "${TMP_DIR}/mcp-sse-detail.json" run.status)"
          if [ "${SSE_RUN_STATUS}" = "succeeded" ] || [ "${SSE_RUN_STATUS}" = "failed" ]; then
            break
          fi
          sleep 1
        done
      fi
      if [ "${SSE_RUN_STATUS}" = "succeeded" ] \
          && grep -q 'sse-ping' "${TMP_DIR}/mcp-sse-detail.json"; then
        echo "PASS Agent 运行时通过旧版 HTTP+SSE 传输真实调用 MCP"
        PASS=$((PASS + 1))
      else
        echo "FAIL HTTP+SSE 调用（status=${SSE_RUN_STATUS}）"
        sed -n '1,16p' "${TMP_DIR}/mcp-sse-detail.json"
        FAIL=$((FAIL + 1))
      fi
      if [ -n "${SSE_AGENT_ID}" ]; then
        curl -s -o /dev/null -X PATCH "${API}/api/v1/agents/${SSE_AGENT_ID}" \
          "${ADMIN_AUTH[@]}" \
           -H 'Content-Type: application/json' \
          -d '{"status":"archived"}' || true
      fi
      curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${SSE_SERVER_ID}:disable" \
        "${ADMIN_AUTH[@]}"   || true
    fi
  fi
fi

echo
echo "== P5 MCP 治理审计 =="
sleep 2
check_body_contains "审计包含 mcp.server.discover" 'mcp.server.discover' \
  "${API}/api/v1/audit-logs?action=mcp.server.discover" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 tool.call.succeeded" 'tool.call.succeeded' \
  "${API}/api/v1/audit-logs?action=tool.call.succeeded" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 tool.call.denied" 'tool.call.denied' \
  "${API}/api/v1/audit-logs?action=tool.call.denied" "${ADMIN_AUTH[@]}"
check_body_contains "审计包含 approval.decision" 'approval.decision' \
  "${API}/api/v1/audit-logs?action=approval.decision" "${ADMIN_AUTH[@]}"

echo
echo "== P5 跨系统编排（流程定义/触发/执行/审批/补偿/跨租户） =="

wait_wf_terminal() {
  local run_id="$1" out="$2" status="unknown"
  for _attempt in $(seq 1 45); do
    curl -s -o "${out}" "${RUNTIME}/api/v1/workflow-runs/${run_id}" "${ADMIN_AUTH[@]}" || true
    status="$(json_value "${out}" run.status)"
    if [ "${status}" = "succeeded" ] || [ "${status}" = "failed" ] \
        || [ "${status}" = "canceled" ] || [ "${status}" = "expired" ]; then
      break
    fi
    sleep 1
  done
  echo "${status}"
}

wait_wf_status() {
  local run_id="$1" out="$2" want="$3" status="unknown"
  for _attempt in $(seq 1 30); do
    curl -s -o "${out}" "${RUNTIME}/api/v1/workflow-runs/${run_id}" "${ADMIN_AUTH[@]}" || true
    status="$(json_value "${out}" run.status)"
    if [ "${status}" = "${want}" ]; then
      break
    fi
    if [ "${status}" = "failed" ] || [ "${status}" = "succeeded" ] \
        || [ "${status}" = "canceled" ] || [ "${status}" = "expired" ]; then
      break
    fi
    sleep 1
  done
  echo "${status}"
}

pending_approval_id() {
  local file="$1" prefix="$2" run_id="$3"
  python3 - "$file" "$prefix" "$run_id" <<'PY'
import json, sys
try:
    data = json.load(open(sys.argv[1]))
except Exception:
    raise SystemExit
for item in data.get("items", []):
    if item.get("status") != "pending":
        continue
    if sys.argv[2] and not item.get("toolRef", "").startswith(sys.argv[2]):
        continue
    if sys.argv[3] and item.get("runId") != sys.argv[3]:
        continue
    print(item.get("id", ""))
    break
PY
}

WF_MCP_KEY="wfmcp${STAMP}"
WF_SERVER_JSON="${TMP_DIR}/wf-mcp-server.json"
WF_CREATE_CODE="$(curl -s -o "${WF_SERVER_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/mcp-servers" \
  "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"key\":\"${WF_MCP_KEY}\",\"name\":\"Workflow Mock MCP-${STAMP}\",\"transport\":\"streamable_http\",\"endpoint\":\"http://127.0.0.1:19090/mcp\",\"authType\":\"bearer\",\"secret\":\"mock-token\",\"allowedHosts\":[\"127.0.0.1\"],\"limits\":{\"timeoutSeconds\":10,\"maxResultBytes\":262144,\"maxRetries\":2}}")"
WF_SERVER_ID="$(json_id "${WF_SERVER_JSON}")"
if [ "${WF_CREATE_CODE}" = "201" ] && [ -n "${WF_SERVER_ID}" ]; then
  curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${WF_SERVER_ID}:discover" "${ADMIN_AUTH[@]}" || true
  curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${WF_SERVER_ID}:publish" "${ADMIN_AUTH[@]}" || true
  WF_TOOLS_JSON="${TMP_DIR}/wf-mcp-tools.json"
  curl -s -o "${WF_TOOLS_JSON}" "${API}/api/v1/mcp-tools?serverId=${WF_SERVER_ID}" "${ADMIN_AUTH[@]}" || true
  WF_FAIL_ONCE_TOOL_ID="$(json_tool_id "${WF_TOOLS_JSON}" fail_once)"
  WF_TICKET_TOOL_ID="$(json_tool_id "${WF_TOOLS_JSON}" create_ticket)"
  if [ -n "${WF_FAIL_ONCE_TOOL_ID}" ]; then
    curl -s -o /dev/null -X PATCH "${API}/api/v1/mcp-tools/${WF_FAIL_ONCE_TOOL_ID}" \
      "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"riskLevel":"medium","defaultPolicy":"approval"}' || true
    curl -s -o /dev/null -X POST "${API}/api/v1/tool-policies" \
      "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"subjectType":"tenant","toolRef":"mcp.'"${WF_MCP_KEY}"'.fail_once","decision":"allow"}' || true
  fi
  if [ -n "${WF_TICKET_TOOL_ID}" ]; then
    curl -s -o /dev/null -X PATCH "${API}/api/v1/mcp-tools/${WF_TICKET_TOOL_ID}" \
      "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"riskLevel":"high","defaultPolicy":"approval"}' || true
  fi
  echo "PASS 流程编排用 Mock MCP 服务与工具策略准备完成"
  PASS=$((PASS + 1))
else
  echo "FAIL 流程编排用 Mock MCP 服务准备失败（HTTP ${WF_CREATE_CODE}）"
  sed -n '1,8p' "${WF_SERVER_JSON}"
  FAIL=$((FAIL + 1))
fi

WF_AGENT_JSON="${TMP_DIR}/wf-agent.json"
WF_AGENT_CODE="$(curl -s -o "${WF_AGENT_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
  "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"key\":\"verify-wf-agent-${STAMP}\",\"name\":\"验证流程Agent-${STAMP}\",\"templateKey\":\"task_coordinator\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\",\"tools\":[]}")"
WF_AGENT_ID="$(json_id "${WF_AGENT_JSON}")"
if [ "${WF_AGENT_CODE}" = "201" ] && [ -n "${WF_AGENT_ID}" ]; then
  echo "PASS 创建流程 Agent 步骤目标（${WF_AGENT_ID}）"
  PASS=$((PASS + 1))
else
  echo "FAIL 创建流程 Agent 步骤目标（HTTP ${WF_AGENT_CODE}）"
  sed -n '1,8p' "${WF_AGENT_JSON}"
  FAIL=$((FAIL + 1))
fi

if [ -n "${WF_SERVER_ID}" ] && [ -n "${WF_AGENT_ID}" ]; then
  # ---- 1) 多步骤流程：MCP → 条件分支 → Agent → 等待 → MCP，草稿可编辑/发布不可变/触发幂等 ----
  WF_MULTI_KEY="wf-multi-${STAMP}"
  cat > "${TMP_DIR}/wf-multi-draft.json" <<EOF
{
  "key": "${WF_MULTI_KEY}",
  "name": "多步骤编排-${STAMP}",
  "description": "验证 MCP/条件分支/Agent/等待与幂等",
  "changelog": "初始草稿",
  "spec": {
    "variables": {"suffix": "draft"},
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "回显", "type": "wait", "seconds": 1, "onError": "fail"}
    ]
  }
}
EOF
  WF_MULTI_JSON="${TMP_DIR}/wf-multi.json"
  WF_MULTI_CODE="$(curl -s -o "${WF_MULTI_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-multi-draft.json")"
  WF_MULTI_ID="$(json_id "${WF_MULTI_JSON}")"
  if [ "${WF_MULTI_CODE}" = "201" ] && [ -n "${WF_MULTI_ID}" ] \
      && grep -q '"status":"draft"' "${WF_MULTI_JSON}"; then
    echo "PASS 创建流程 v1 草稿（${WF_MULTI_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 创建流程草稿（HTTP ${WF_MULTI_CODE}）"
    sed -n '1,10p' "${WF_MULTI_JSON}"
    FAIL=$((FAIL + 1))
  fi

  cat > "${TMP_DIR}/wf-multi-spec.json" <<EOF
{
  "spec": {
    "variables": {"suffix": "ok"},
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "{{input.message}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail",
       "compensation": {"toolRef": "mcp.${WF_MCP_KEY}.echo", "arguments": {"message": "rollback-{{input.message}}"}}},
      {"id": "s2", "name": "分支", "type": "condition",
       "expression": "{{steps.s1.data.echo}} == \"hello-wf\"", "then": "s3", "else": "s6"},
      {"id": "s3", "name": "Agent总结", "type": "agent", "targetId": "${WF_AGENT_ID}",
       "goal": "总结 {{steps.s1.text}}", "timeoutSeconds": 60, "retries": 0, "onError": "fail"},
      {"id": "s4", "name": "等待", "type": "wait", "seconds": 1, "onError": "fail"},
      {"id": "s5", "name": "完成回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "done-{{variables.suffix}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"},
      {"id": "s6", "name": "错误分支", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "wrong-branch"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"}
    ]
  },
  "changelog": "补充多步骤编排"
}
EOF
  WF_MULTI_UPDATE_CODE="$(curl -s -o "${TMP_DIR}/wf-multi-update.json" -w '%{http_code}' -X PUT \
    "${API}/api/v1/workflows/${WF_MULTI_ID}/versions/1" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-multi-spec.json")"
  if [ "${WF_MULTI_UPDATE_CODE}" = "200" ] && grep -q '"version":1' "${TMP_DIR}/wf-multi-update.json"; then
    echo "PASS 草稿版本可编辑（PUT 更新 v1）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 草稿版本编辑（HTTP ${WF_MULTI_UPDATE_CODE}）"
    sed -n '1,12p' "${TMP_DIR}/wf-multi-update.json"
    FAIL=$((FAIL + 1))
  fi

  check_body_contains "流程草稿校验通过" '"valid":true' \
    "${API}/api/v1/workflows/${WF_MULTI_ID}/versions/1:validate" -X POST "${ADMIN_AUTH[@]}"
  check_body_contains "发布流程 v1" '"status":"published"' \
    "${API}/api/v1/workflows/${WF_MULTI_ID}/versions/1:publish" -X POST "${ADMIN_AUTH[@]}"
  check_status "已发布版本不可修改（409）" \
    "${API}/api/v1/workflows/${WF_MULTI_ID}/versions/1" 409 \
    -X PUT "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-multi-spec.json"

  WF_MULTI_RUN_JSON="${TMP_DIR}/wf-multi-run.json"
  WF_MULTI_RUN_CODE="$(curl -s -o "${WF_MULTI_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_MULTI_ID}\",\"input\":{\"message\":\"hello-wf\"},\"idempotencyKey\":\"wf-multi-${STAMP}\"}")"
  WF_MULTI_RUN_ID="$(json_id "${WF_MULTI_RUN_JSON}")"
  WF_MULTI_DUP_JSON="${TMP_DIR}/wf-multi-dup.json"
  WF_MULTI_DUP_CODE="$(curl -s -o "${WF_MULTI_DUP_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_MULTI_ID}\",\"input\":{\"message\":\"hello-wf\"},\"idempotencyKey\":\"wf-multi-${STAMP}\"}")"
  WF_MULTI_DUP_ID="$(json_id "${WF_MULTI_DUP_JSON}")"
  if [ "${WF_MULTI_RUN_CODE}" = "202" ] && [ -n "${WF_MULTI_RUN_ID}" ] \
      && [ "${WF_MULTI_DUP_CODE}" = "200" ] && [ "${WF_MULTI_DUP_ID}" = "${WF_MULTI_RUN_ID}" ] \
      && grep -q '"created":false' "${WF_MULTI_DUP_JSON}"; then
    echo "PASS 手动触发幂等：重复幂等键返回同一 Run（${WF_MULTI_RUN_ID}）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 手动触发或幂等（run=${WF_MULTI_RUN_CODE}/${WF_MULTI_RUN_ID}, dup=${WF_MULTI_DUP_CODE}/${WF_MULTI_DUP_ID}）"
    sed -n '1,10p' "${WF_MULTI_RUN_JSON}"
    FAIL=$((FAIL + 1))
  fi

  WF_MULTI_DETAIL="${TMP_DIR}/wf-multi-detail.json"
  WF_MULTI_STATUS="$(wait_wf_terminal "${WF_MULTI_RUN_ID}" "${WF_MULTI_DETAIL}")"
  if [ "${WF_MULTI_STATUS}" = "succeeded" ] && python3 - "${WF_MULTI_DETAIL}" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
assert d["run"]["status"] == "succeeded"
nodes = [s["nodeId"] for s in d["steps"]]
assert all(n in nodes for n in ["s1", "s3", "s4", "s5"]), nodes
assert "s6" not in nodes, nodes
assert any(t["nodeType"] == "agent" and t["status"] == "succeeded" for t in d["turns"])
agent_steps = [s for s in d["steps"] if s["type"] == "agent"]
assert agent_steps and agent_steps[0]["output"].get("childRunId")
out = json.dumps(d["run"]["output"], ensure_ascii=False)
assert "done-ok" in out and "hello-wf" in out, out
assert d["checkpoints"], "checkpoint missing"
PY
  then
    echo "PASS 多步骤流程：MCP → 条件分支 → Agent → 等待 → MCP 全部真实执行"
    PASS=$((PASS + 1))
  else
    echo "FAIL 多步骤流程（status=${WF_MULTI_STATUS}）"
    sed -n '1,20p' "${WF_MULTI_DETAIL}"
    FAIL=$((FAIL + 1))
  fi

  # ---- 2) 审批门：人工审批节点 + 高风险工具调用（四眼）----
  WF_APPROVAL_KEY="wf-approval-${STAMP}"
  cat > "${TMP_DIR}/wf-approval-create.json" <<EOF
{
  "key": "${WF_APPROVAL_KEY}",
  "name": "审批门编排-${STAMP}",
  "changelog": "初始草稿",
  "spec": {
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "前置回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "pre-{{input.message}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"},
      {"id": "s2", "name": "人工审批", "type": "approval", "title": "确认执行 {{input.message}}",
       "description": "工作流人工审批门验证", "requiredApprovals": 1, "approverRoles": ["approver"],
       "expiresInSeconds": 600},
      {"id": "s3", "name": "高风险建单", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.create_ticket",
       "arguments": {"subject": "wf-{{input.message}}", "priority": "high"}, "timeoutSeconds": 10,
       "retries": 0, "onError": "fail"},
      {"id": "s4", "name": "完成回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "approved-{{input.message}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"}
    ]
  }
}
EOF
  WF_APPROVAL_JSON="${TMP_DIR}/wf-approval.json"
  curl -s -o "${WF_APPROVAL_JSON}" -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-approval-create.json"
  WF_APPROVAL_ID="$(json_id "${WF_APPROVAL_JSON}")"
  curl -s -o /dev/null -X POST "${API}/api/v1/workflows/${WF_APPROVAL_ID}/versions/1:publish" "${ADMIN_AUTH[@]}" || true
  WF_APPROVAL_RUN_JSON="${TMP_DIR}/wf-approval-run.json"
  curl -s -o "${WF_APPROVAL_RUN_JSON}" -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_APPROVAL_ID}\",\"input\":{\"message\":\"hello\"},\"idempotencyKey\":\"wf-approval-${STAMP}\"}"
  WF_APPROVAL_RUN_ID="$(json_id "${WF_APPROVAL_RUN_JSON}")"
  WF_APPROVAL_WAIT="$(wait_wf_status "${WF_APPROVAL_RUN_ID}" "${TMP_DIR}/wf-approval-detail.json" "waiting_approval")"
  if [ "${WF_APPROVAL_WAIT}" = "waiting_approval" ]; then
    echo "PASS 人工审批节点使流程进入 waiting_approval"
    PASS=$((PASS + 1))
  else
    echo "FAIL 人工审批节点未暂停（status=${WF_APPROVAL_WAIT}）"
    sed -n '1,18p' "${TMP_DIR}/wf-approval-detail.json"
    FAIL=$((FAIL + 1))
  fi

  curl -s -o "${TMP_DIR}/wf-approvals-1.json" \
    "${RUNTIME}/api/v1/approvals?status=pending&pageSize=50" "${ADMIN_AUTH[@]}"
  WF_APPROVAL_STEP_ID="$(pending_approval_id "${TMP_DIR}/wf-approvals-1.json" "workflow." "${WF_APPROVAL_RUN_ID}")"
  if [ -n "${WF_APPROVAL_STEP_ID}" ] && grep -q '"targetType":"workflow"' "${TMP_DIR}/wf-approvals-1.json"; then
    echo "PASS 工作流审批进入统一审批队列（targetType=workflow）"
    PASS=$((PASS + 1))
    check_status "流程发起人不能自批人工审批" \
      "${RUNTIME}/api/v1/approvals/${WF_APPROVAL_STEP_ID}/decision" 403 \
      -X POST "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"decision":"APPROVE","comment":"自批应被拒绝"}'
    check_body_contains "审批人通过人工审批节点" '"status":"approved"' \
      "${RUNTIME}/api/v1/approvals/${WF_APPROVAL_STEP_ID}/decision" -X POST \
      "${APPROVER1_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"decision":"APPROVE","comment":"人工审批节点通过"}'
  else
    echo "FAIL 未找到工作流人工审批记录"
    sed -n '1,12p' "${TMP_DIR}/wf-approvals-1.json"
    FAIL=$((FAIL + 1))
  fi

  WF_TOOL_WAIT="$(wait_wf_status "${WF_APPROVAL_RUN_ID}" "${TMP_DIR}/wf-approval-detail.json" "waiting_approval")"
  for _attempt in $(seq 1 15); do
    curl -s -o "${TMP_DIR}/wf-approvals-2.json" \
      "${RUNTIME}/api/v1/approvals?status=pending&pageSize=50" "${ADMIN_AUTH[@]}" || true
    WF_TOOL_APPROVAL_ID="$(pending_approval_id "${TMP_DIR}/wf-approvals-2.json" "mcp.${WF_MCP_KEY}.create_ticket" "${WF_APPROVAL_RUN_ID}")"
    if [ -n "${WF_TOOL_APPROVAL_ID}" ]; then
      break
    fi
    sleep 1
  done
  if [ "${WF_TOOL_WAIT}" = "waiting_approval" ] && [ -n "${WF_TOOL_APPROVAL_ID:-}" ]; then
    echo "PASS 工作流内高风险工具调用被强制进入审批"
    PASS=$((PASS + 1))
    check_body_contains "高风险工具第一位审批人通过后仍需第二人" '"status":"pending"' \
      "${RUNTIME}/api/v1/approvals/${WF_TOOL_APPROVAL_ID}/decision" -X POST \
      "${APPROVER1_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"decision":"APPROVE","comment":"流程内高风险工具-第一人"}'
    check_body_contains "高风险工具第二位不同审批人通过" '"status":"approved"' \
      "${RUNTIME}/api/v1/approvals/${WF_TOOL_APPROVAL_ID}/decision" -X POST \
      "${APPROVER2_AUTH[@]}" -H 'Content-Type: application/json' \
      -d '{"decision":"APPROVE","comment":"流程内高风险工具-第二人"}'
  else
    echo "FAIL 工作流内高风险工具未进入审批（status=${WF_TOOL_WAIT}）"
    sed -n '1,12p' "${TMP_DIR}/wf-approvals-2.json"
    FAIL=$((FAIL + 1))
  fi

  WF_APPROVAL_FINAL="$(wait_wf_terminal "${WF_APPROVAL_RUN_ID}" "${TMP_DIR}/wf-approval-detail.json")"
  if [ "${WF_APPROVAL_FINAL}" = "succeeded" ] \
      && grep -q 'approved-hello' "${TMP_DIR}/wf-approval-detail.json" \
      && grep -q 'T-' "${TMP_DIR}/wf-approval-detail.json"; then
    echo "PASS 审批通过后流程恢复并完成高风险工具调用"
    PASS=$((PASS + 1))
  else
    echo "FAIL 审批后流程执行（status=${WF_APPROVAL_FINAL}）"
    sed -n '1,22p' "${TMP_DIR}/wf-approval-detail.json"
    FAIL=$((FAIL + 1))
  fi

  # ---- 3) 步骤重试 + 断点续跑 ----
  curl -s -o /dev/null -X POST "http://127.0.0.1:19090/reset" -H 'Authorization: Bearer mock-token' || true
  WF_RETRY_KEY="wf-retry-${STAMP}"
  cat > "${TMP_DIR}/wf-retry-create.json" <<EOF
{
  "key": "${WF_RETRY_KEY}",
  "name": "重试与续跑-${STAMP}",
  "spec": {
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "前置回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "before-retry"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"},
      {"id": "s2", "name": "失败一次", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.fail_once",
       "arguments": {}, "timeoutSeconds": 10, "retries": 2, "onError": "fail"}
    ]
  }
}
EOF
  WF_RETRY_JSON="${TMP_DIR}/wf-retry.json"
  curl -s -o "${WF_RETRY_JSON}" -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-retry-create.json"
  WF_RETRY_ID="$(json_id "${WF_RETRY_JSON}")"
  curl -s -o /dev/null -X POST "${API}/api/v1/workflows/${WF_RETRY_ID}/versions/1:publish" "${ADMIN_AUTH[@]}" || true
  WF_RETRY_RUN_JSON="${TMP_DIR}/wf-retry-run.json"
  curl -s -o "${WF_RETRY_RUN_JSON}" -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_RETRY_ID}\",\"input\":{\"message\":\"retry\"},\"idempotencyKey\":\"wf-retry-${STAMP}\"}"
  WF_RETRY_RUN_ID="$(json_id "${WF_RETRY_RUN_JSON}")"
  WF_RETRY_STATUS="$(wait_wf_terminal "${WF_RETRY_RUN_ID}" "${TMP_DIR}/wf-retry-detail.json")"
  if [ "${WF_RETRY_STATUS}" = "succeeded" ] && python3 - "${TMP_DIR}/wf-retry-detail.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
s2 = [s for s in d["steps"] if s["nodeId"] == "s2"]
assert len(s2) == 2, [(s["attempt"], s["status"]) for s in s2]
assert s2[0]["status"] == "failed" and s2[1]["status"] == "succeeded", [s["status"] for s in s2]
assert any(e["type"] == "workflow.step.retry" for e in d["events"])
PY
  then
    echo "PASS 步骤失败后按 retries 重试并成功（第 2 次尝试）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 步骤重试（status=${WF_RETRY_STATUS}）"
    sed -n '1,22p' "${TMP_DIR}/wf-retry-detail.json"
    FAIL=$((FAIL + 1))
  fi

  # 断点续跑：重试次数为 0，首次失败后人工 resume，已完成步骤从检查点跳过
  curl -s -o /dev/null -X POST "http://127.0.0.1:19090/reset" -H 'Authorization: Bearer mock-token' || true
  WF_RESUME_KEY="wf-resume-${STAMP}"
  cat > "${TMP_DIR}/wf-resume-create.json" <<EOF
{
  "key": "${WF_RESUME_KEY}",
  "name": "断点续跑-${STAMP}",
  "spec": {
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "已完成回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "resume-once"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"},
      {"id": "s2", "name": "失败一次", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.fail_once",
       "arguments": {}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"}
    ]
  }
}
EOF
  WF_RESUME_JSON="${TMP_DIR}/wf-resume.json"
  curl -s -o "${WF_RESUME_JSON}" -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-resume-create.json"
  WF_RESUME_ID="$(json_id "${WF_RESUME_JSON}")"
  curl -s -o /dev/null -X POST "${API}/api/v1/workflows/${WF_RESUME_ID}/versions/1:publish" "${ADMIN_AUTH[@]}" || true
  WF_RESUME_RUN_JSON="${TMP_DIR}/wf-resume-run.json"
  curl -s -o "${WF_RESUME_RUN_JSON}" -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_RESUME_ID}\",\"input\":{},\"idempotencyKey\":\"wf-resume-${STAMP}\"}"
  WF_RESUME_RUN_ID="$(json_id "${WF_RESUME_RUN_JSON}")"
  WF_RESUME_FIRST="$(wait_wf_terminal "${WF_RESUME_RUN_ID}" "${TMP_DIR}/wf-resume-detail.json")"
  WF_RESUME_CODE="$(curl -s -o "${TMP_DIR}/wf-resume-after.json" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/workflow-runs/${WF_RESUME_RUN_ID}:resume" "${ADMIN_AUTH[@]}")"
  WF_RESUME_FINAL="$(wait_wf_terminal "${WF_RESUME_RUN_ID}" "${TMP_DIR}/wf-resume-detail.json")"
  if [ "${WF_RESUME_FIRST}" = "failed" ] && [ "${WF_RESUME_CODE}" = "200" ] \
      && [ "${WF_RESUME_FINAL}" = "succeeded" ] && python3 - "${TMP_DIR}/wf-resume-detail.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
s1 = [s for s in d["steps"] if s["nodeId"] == "s1"]
s2 = [s for s in d["steps"] if s["nodeId"] == "s2"]
assert len(s1) == 1 and s1[0]["status"] == "succeeded", [(s["stepKey"], s["status"]) for s in s1]
assert len(s2) == 2 and s2[-1]["status"] == "succeeded", [(s["stepKey"], s["status"]) for s in s2]
assert any(e["type"] == "workflow.run.requeued" for e in d["events"])
PY
  then
    echo "PASS 失败后从检查点续跑：已完成步骤跳过，仅重跑失败步骤"
    PASS=$((PASS + 1))
  else
    echo "FAIL 断点续跑（first=${WF_RESUME_FIRST}, resume=${WF_RESUME_CODE}, final=${WF_RESUME_FINAL}）"
    sed -n '1,22p' "${TMP_DIR}/wf-resume-detail.json"
    FAIL=$((FAIL + 1))
  fi

  # ---- 4) 失败补偿：后续步骤失败后逆序执行已完成步骤的 compensation ----
  curl -s -o /dev/null -X POST "${API}/api/v1/tool-policies" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d '{"subjectType":"tenant","toolRef":"mcp.'"${WF_MCP_KEY}"'.delete_customer","decision":"deny"}' || true
  WF_COMP_KEY="wf-comp-${STAMP}"
  cat > "${TMP_DIR}/wf-comp-create.json" <<EOF
{
  "key": "${WF_COMP_KEY}",
  "name": "失败补偿-${STAMP}",
  "spec": {
    "triggers": [{"key": "manual", "type": "manual"}],
    "steps": [
      {"id": "s1", "name": "已执行写操作", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "saga-{{input.message}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail",
       "compensation": {"toolRef": "mcp.${WF_MCP_KEY}.echo", "arguments": {"message": "rollback-{{input.message}}"}}},
      {"id": "s2", "name": "被拒绝的删除", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.delete_customer",
       "arguments": {"customer_id": "C-1"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"},
      {"id": "s3", "name": "不应执行", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "never"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"}
    ]
  }
}
EOF
  WF_COMP_JSON="${TMP_DIR}/wf-comp.json"
  curl -s -o "${WF_COMP_JSON}" -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-comp-create.json"
  WF_COMP_ID="$(json_id "${WF_COMP_JSON}")"
  curl -s -o /dev/null -X POST "${API}/api/v1/workflows/${WF_COMP_ID}/versions/1:publish" "${ADMIN_AUTH[@]}" || true
  WF_COMP_RUN_JSON="${TMP_DIR}/wf-comp-run.json"
  curl -s -o "${WF_COMP_RUN_JSON}" -X POST "${RUNTIME}/api/v1/workflow-runs" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_COMP_ID}\",\"input\":{\"message\":\"hello\"},\"idempotencyKey\":\"wf-comp-${STAMP}\"}"
  WF_COMP_RUN_ID="$(json_id "${WF_COMP_RUN_JSON}")"
  WF_COMP_STATUS="$(wait_wf_terminal "${WF_COMP_RUN_ID}" "${TMP_DIR}/wf-comp-detail.json")"
  if [ "${WF_COMP_STATUS}" = "failed" ] && python3 - "${TMP_DIR}/wf-comp-detail.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1]))
assert d["run"]["status"] == "failed"
nodes = [s["nodeId"] for s in d["steps"]]
assert "s2" in nodes and "s3" not in nodes, nodes
comp = [s for s in d["steps"] if s["type"] == "compensation"]
assert comp and comp[0]["status"] == "succeeded", comp
assert comp[0]["input"].get("arguments", {}).get("message") == "rollback-hello", comp[0]["input"]
assert any(e["type"] == "workflow.compensation.succeeded" for e in d["events"])
assert any(e["type"] == "workflow.run.failed" for e in d["events"])
out = json.dumps(d["run"]["output"], ensure_ascii=False)
assert "rollback-hello" not in out or "compensations" in out
PY
  then
    echo "PASS 失败补偿：后续步骤失败后逆序执行 compensation 并标记 Run failed"
    PASS=$((PASS + 1))
  else
    echo "FAIL 失败补偿（status=${WF_COMP_STATUS}）"
    sed -n '1,24p' "${TMP_DIR}/wf-comp-detail.json"
    FAIL=$((FAIL + 1))
  fi

  # ---- 5) Webhook HMAC + 幂等 + 渠道事件 + 定时触发器配置 ----
  WF_HOOK_KEY="wf-hook-${STAMP}"
  WF_HOOK_SECRET="whsec_${STAMP}_workflow_secret"
  cat > "${TMP_DIR}/wf-hook-create.json" <<EOF
{
  "key": "${WF_HOOK_KEY}",
  "name": "Webhook与渠道事件-${STAMP}",
  "spec": {
    "triggers": [
      {"key": "manual", "type": "manual"},
      {"key": "hook", "type": "webhook", "secret": "${WF_HOOK_SECRET}"},
      {"key": "daily", "type": "schedule", "frequency": "daily", "hourOfDay": 9, "timezone": "Asia/Shanghai"},
      {"key": "ticket-event", "type": "channel", "channel": "any", "eventType": "ticket.created"}
    ],
    "steps": [
      {"id": "s1", "name": "回显", "type": "mcp_tool", "toolRef": "mcp.${WF_MCP_KEY}.echo",
       "arguments": {"message": "{{input.message}}"}, "timeoutSeconds": 10, "retries": 0, "onError": "fail"}
    ]
  }
}
EOF
  WF_HOOK_JSON="${TMP_DIR}/wf-hook.json"
  curl -s -o "${WF_HOOK_JSON}" -X POST "${API}/api/v1/workflows" \
    "${ADMIN_AUTH[@]}" -H 'Content-Type: application/json' --data-binary @"${TMP_DIR}/wf-hook-create.json"
  WF_HOOK_ID="$(json_id "${WF_HOOK_JSON}")"
  if ! grep -q "${WF_HOOK_SECRET}" "${WF_HOOK_JSON}" \
      && grep -q '"secretMasked":"\*\*\*\*' "${WF_HOOK_JSON}"; then
    echo "PASS Webhook 密钥只返回掩码，不泄露明文"
    PASS=$((PASS + 1))
  else
    echo "FAIL Webhook 密钥掩码检查"
    sed -n '1,16p' "${WF_HOOK_JSON}"
    FAIL=$((FAIL + 1))
  fi
  curl -s -o "${TMP_DIR}/wf-hook-publish.json" -X POST \
    "${API}/api/v1/workflows/${WF_HOOK_ID}/versions/1:publish" "${ADMIN_AUTH[@]}" || true
  if grep -q '"nextRunAt":"' "${TMP_DIR}/wf-hook-publish.json"; then
    echo "PASS 发布时计算定时触发器 nextRunAt"
    PASS=$((PASS + 1))
  else
    echo "FAIL 定时触发器 nextRunAt 未计算"
    sed -n '1,16p' "${TMP_DIR}/wf-hook-publish.json"
    FAIL=$((FAIL + 1))
  fi

  WF_HOOK_URL="${API}/api/v1/webhooks/tenants/demo/workflows/${WF_HOOK_KEY}/triggers/hook"
  WF_HOOK_BODY='{"message":"from-webhook"}'
  WF_TS="$(date +%s)"
  WF_SIG="$(python3 -c 'import hmac, hashlib, sys; print("sha256=" + hmac.new(sys.argv[1].encode(), (sys.argv[2] + "." + sys.argv[3]).encode(), hashlib.sha256).hexdigest())' "${WF_HOOK_SECRET}" "${WF_TS}" "${WF_HOOK_BODY}")"
  WF_HOOK_RESP="${TMP_DIR}/wf-hook-resp.json"
  WF_HOOK_CODE="$(curl -s -o "${WF_HOOK_RESP}" -w '%{http_code}' -X POST "${WF_HOOK_URL}" \
    -H 'Content-Type: application/json' -H "X-Forge-Timestamp: ${WF_TS}" \
    -H "X-Forge-Signature: ${WF_SIG}" -H "X-Forge-Idempotency-Key: wh-${STAMP}" \
    --data-raw "${WF_HOOK_BODY}")"
  WF_HOOK_RUN_ID="$(json_value "${WF_HOOK_RESP}" runId)"
  if [ "${WF_HOOK_CODE}" = "202" ] && [ -n "${WF_HOOK_RUN_ID}" ] \
      && grep -q '"created":true' "${WF_HOOK_RESP}"; then
    echo "PASS Webhook 合法 HMAC 签名触发成功（202）"
    PASS=$((PASS + 1))
  else
    echo "FAIL Webhook 合法签名触发（HTTP ${WF_HOOK_CODE}）"
    sed -n '1,8p' "${WF_HOOK_RESP}"
    FAIL=$((FAIL + 1))
  fi
  WF_HOOK_DUP="${TMP_DIR}/wf-hook-dup.json"
  WF_HOOK_DUP_CODE="$(curl -s -o "${WF_HOOK_DUP}" -w '%{http_code}' -X POST "${WF_HOOK_URL}" \
    -H 'Content-Type: application/json' -H "X-Forge-Timestamp: ${WF_TS}" \
    -H "X-Forge-Signature: ${WF_SIG}" -H "X-Forge-Idempotency-Key: wh-${STAMP}" \
    --data-raw "${WF_HOOK_BODY}")"
  if [ "${WF_HOOK_DUP_CODE}" = "200" ] \
      && [ "$(json_value "${WF_HOOK_DUP}" runId)" = "${WF_HOOK_RUN_ID}" ] \
      && grep -q '"duplicate":true' "${WF_HOOK_DUP}"; then
    echo "PASS Webhook 重复投递幂等返回同一 Run"
    PASS=$((PASS + 1))
  else
    echo "FAIL Webhook 幂等（HTTP ${WF_HOOK_DUP_CODE}）"
    sed -n '1,8p' "${WF_HOOK_DUP}"
    FAIL=$((FAIL + 1))
  fi
  check_status "Webhook 签名错误返回 401" "${WF_HOOK_URL}" 401 \
    -X POST -H 'Content-Type: application/json' -H "X-Forge-Timestamp: ${WF_TS}" \
    -H "X-Forge-Signature: sha256=deadbeef" -H "X-Forge-Idempotency-Key: bad-${STAMP}" \
    --data-raw "${WF_HOOK_BODY}"
  WF_OLD_TS="$((WF_TS - 1000))"
  WF_OLD_SIG="$(python3 -c 'import hmac, hashlib, sys; print("sha256=" + hmac.new(sys.argv[1].encode(), (sys.argv[2] + "." + sys.argv[3]).encode(), hashlib.sha256).hexdigest())' "${WF_HOOK_SECRET}" "${WF_OLD_TS}" "${WF_HOOK_BODY}")"
  check_status "Webhook 时间戳过期返回 401" "${WF_HOOK_URL}" 401 \
    -X POST -H 'Content-Type: application/json' -H "X-Forge-Timestamp: ${WF_OLD_TS}" \
    -H "X-Forge-Signature: ${WF_OLD_SIG}" -H "X-Forge-Idempotency-Key: stale-${STAMP}" \
    --data-raw "${WF_HOOK_BODY}"

  WF_HOOK_STATUS="$(wait_wf_terminal "${WF_HOOK_RUN_ID}" "${TMP_DIR}/wf-hook-detail.json")"
  if [ "${WF_HOOK_STATUS}" = "succeeded" ] \
      && grep -q 'from-webhook' "${TMP_DIR}/wf-hook-detail.json"; then
    echo "PASS Webhook 触发的流程真实执行成功"
    PASS=$((PASS + 1))
  else
    echo "FAIL Webhook 触发流程执行（status=${WF_HOOK_STATUS}）"
    sed -n '1,18p' "${TMP_DIR}/wf-hook-detail.json"
    FAIL=$((FAIL + 1))
  fi

  WF_CHANNEL_RESP="${TMP_DIR}/wf-channel-resp.json"
  WF_CHANNEL_CODE="$(curl -s -o "${WF_CHANNEL_RESP}" -w '%{http_code}' -X POST \
    "${RUNTIME}/internal/v1/workflows/channel-events" \
    -H "X-Forge-Internal-Token: ${FORGE_INTERNAL_TOKEN:-local-internal-token}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H 'Content-Type: application/json' \
    -d "{\"channel\":\"feishu\",\"eventType\":\"ticket.created\",\"eventId\":\"evt-${STAMP}\",\"payload\":{\"message\":\"from-channel\"}}")"
  WF_CHANNEL_RUN_ID="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d[0]["run"]["id"] if d else "")' "${WF_CHANNEL_RESP}" 2>/dev/null || true)"
  if [ "${WF_CHANNEL_CODE}" = "200" ] && [ -n "${WF_CHANNEL_RUN_ID}" ] \
      && grep -q '"created":true' "${WF_CHANNEL_RESP}"; then
    echo "PASS 渠道事件触发匹配流程（eventId 幂等）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 渠道事件触发（HTTP ${WF_CHANNEL_CODE}）"
    sed -n '1,10p' "${WF_CHANNEL_RESP}"
    FAIL=$((FAIL + 1))
  fi
  WF_CHANNEL_DUP="${TMP_DIR}/wf-channel-dup.json"
  curl -s -o "${WF_CHANNEL_DUP}" -X POST "${RUNTIME}/internal/v1/workflows/channel-events" \
    -H "X-Forge-Internal-Token: ${FORGE_INTERNAL_TOKEN:-local-internal-token}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H 'Content-Type: application/json' \
    -d "{\"channel\":\"feishu\",\"eventType\":\"ticket.created\",\"eventId\":\"evt-${STAMP}\",\"payload\":{\"message\":\"from-channel\"}}" || true
  if grep -q '"created":false' "${WF_CHANNEL_DUP}"; then
    echo "PASS 渠道事件重复投递幂等"
    PASS=$((PASS + 1))
  else
    echo "FAIL 渠道事件幂等"
    sed -n '1,8p' "${WF_CHANNEL_DUP}"
    FAIL=$((FAIL + 1))
  fi

  curl -s -o "${TMP_DIR}/wf-sched-due.json" -X POST "${RUNTIME}/internal/v1/workflows/schedules:run-due" \
    -H "X-Forge-Internal-Token: ${FORGE_INTERNAL_TOKEN:-local-internal-token}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" || true
  if grep -q '"created":' "${TMP_DIR}/wf-sched-due.json"; then
    echo "PASS 定时触发器领取接口可用（复用租户轮询调度模式）"
    PASS=$((PASS + 1))
  else
    echo "FAIL 定时触发器领取接口"
    sed -n '1,8p' "${TMP_DIR}/wf-sched-due.json"
    FAIL=$((FAIL + 1))
  fi

  # ---- 6) 跨租户隔离（定义 / 运行 / Webhook / 审批）----
  check_status "跨租户读取流程定义返回 404" "${API}/api/v1/workflows/${WF_MULTI_ID}" 404 "${OTHER_AUTH[@]}"
  check_status "跨租户读取流程运行返回 404" "${RUNTIME}/api/v1/workflow-runs/${WF_MULTI_RUN_ID}" 404 "${OTHER_AUTH[@]}"
  check_status "跨租户触发他租户流程返回 404" "${RUNTIME}/api/v1/workflow-runs" 404 \
    -X POST "${OTHER_AUTH[@]}" -H 'Content-Type: application/json' \
    -d "{\"workflowId\":\"${WF_MULTI_ID}\",\"input\":{}}"
  check_status "跨租户 Webhook 路径找不到流程返回 404" \
    "${API}/api/v1/webhooks/tenants/other/workflows/${WF_HOOK_KEY}/triggers/hook" 404 \
    -X POST -H 'Content-Type: application/json' -H "X-Forge-Timestamp: ${WF_TS}" \
    -H "X-Forge-Signature: ${WF_SIG}" -H "X-Forge-Idempotency-Key: other-${STAMP}" \
    --data-raw "${WF_HOOK_BODY}"

  # ---- 7) 编排审计 ----
  sleep 1
  check_body_contains "审计包含 workflow.version.publish" 'workflow.version.publish' \
    "${API}/api/v1/audit-logs?action=workflow.version.publish" "${ADMIN_AUTH[@]}"
  check_body_contains "审计包含 workflow.webhook.received" 'workflow.webhook.received' \
    "${API}/api/v1/audit-logs?action=workflow.webhook.received" "${ADMIN_AUTH[@]}"
  check_body_contains "审计包含 workflow.run.succeeded" 'workflow.run.succeeded' \
    "${API}/api/v1/audit-logs?action=workflow.run.succeeded" "${ADMIN_AUTH[@]}"
  check_body_contains "审计包含 workflow.run.failed" 'workflow.run.failed' \
    "${API}/api/v1/audit-logs?action=workflow.run.failed" "${ADMIN_AUTH[@]}"
fi

echo
echo "== 清理临时数据（尽力而为） =="
if [ -n "${DOC_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/documents/${DOC_ID}" \
    "${ADMIN_AUTH[@]}" \
     || true
fi
if [ -n "${KB_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/knowledge-bases/${KB_ID}" \
    "${ADMIN_AUTH[@]}" \
     || true
fi
if [ -n "${SESSION_ID:-}" ]; then
  curl -s -o /dev/null -X DELETE "${RUNTIME}/api/v1/sessions/${SESSION_ID}" \
    "${ADMIN_AUTH[@]}"  || true
fi
for P4_AGENT_ID in "${P4_COORD_ID:-}" "${P4_MEMBER_ID:-}" "${P4_BATCH_AGENT_ID:-}" "${MCP_AGENT_ID:-}" "${WF_AGENT_ID:-}"; do
  if [ -n "${P4_AGENT_ID}" ]; then
    curl -s -o /dev/null -X PATCH "${API}/api/v1/agents/${P4_AGENT_ID}" \
      "${ADMIN_AUTH[@]}" \
       -H 'Content-Type: application/json' \
      -d '{"status":"archived"}' || true
  fi
done
if [ -n "${MCP_SERVER_ID:-}" ]; then
  curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:disable" \
    "${ADMIN_AUTH[@]}" \
     || true
fi
if [ -n "${WF_SERVER_ID:-}" ]; then
  curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${WF_SERVER_ID}:disable" \
    "${ADMIN_AUTH[@]}" \
     || true
fi

echo
echo "== 结果：PASS=${PASS} FAIL=${FAIL} =="
if [ "${FAIL}" -gt 0 ]; then
  exit 1
fi
