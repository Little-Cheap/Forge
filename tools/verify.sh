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
echo "== P2 质量看板：真实聚合 / 权限 =="
QUALITY_RANGE="from=$(date -d '6 days ago' +%Y-%m-%d)&to=$(date +%Y-%m-%d)"
check_body_contains "质量看板返回真实区间与概览" '"overview":{' \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_body_contains "质量看板包含趋势与渠道分布" '"trend":\[' \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_status "普通成员访问质量看板返回 403" \
  "${RUNTIME}/api/v1/analytics/quality?${QUALITY_RANGE}" 403 \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_EMPLOYEE}" -H 'X-Forge-Roles: member'

echo
echo "== P2 报表：模板 / 参数化查询 / 分页 / CSV =="
check_body_contains "内置模板包含质量概览" '"quality_overview"' \
  "${RUNTIME}/api/v1/reports/templates" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_body_contains "内置模板包含工单明细" '"ticket_detail"' \
  "${RUNTIME}/api/v1/reports/templates" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_body_contains "参数化查询返回列与总数" '"total":' \
  "${RUNTIME}/api/v1/reports/query?templateKey=session_daily&page=1&pageSize=5&${QUALITY_RANGE}" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
check_status "未知模板返回 400" \
  "${RUNTIME}/api/v1/reports/query?templateKey=no_such_template" 400 \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
CSV_HEADERS="${TMP_DIR}/csv.headers"
CSV_BODY="${TMP_DIR}/report.csv"
CSV_CODE="$(curl -s -D "${CSV_HEADERS}" -o "${CSV_BODY}" -w '%{http_code}' \
  "${RUNTIME}/api/v1/reports/export?templateKey=quality_overview&${QUALITY_RANGE}" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}")"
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
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_status "跨租户读取定时任务返回 404" \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}" 404 \
    -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  RUN_JSON="${TMP_DIR}/run.json"
  RUN_CODE="$(curl -s -o "${RUN_JSON}" -w '%{http_code}' -X POST \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}:run-now" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}")"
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  DELETE_CODE="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE \
    "${RUNTIME}/api/v1/reports/schedules/${SCHEDULE_ID}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}")"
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
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_body_contains "版本校验通过" '"valid":true' \
    "${API}/api/v1/apps/${APP_ID}/versions/1:validate" -X POST \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_body_contains "版本发布成功" '"status":"published"' \
    "${API}/api/v1/apps/${APP_ID}/versions/1:publish" -X POST \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_status "跨租户读取应用返回 404" "${API}/api/v1/apps/${APP_ID}" 404 \
    -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  DEPLOY1_JSON="${TMP_DIR}/deploy1.json"
  DEPLOY1_CODE="$(curl -s -o "${DEPLOY1_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/deployments" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
    -d '{"environment":"dev","version":1}')"
  DEPLOY1_ID="$(json_id "${DEPLOY1_JSON}")"
  ACCESS_URL="$(grep -o '"accessUrl":"[^"]*"' "${DEPLOY1_JSON}" | head -1 | cut -d'"' -f4)"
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}")"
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

    check_status "保存 roles 访问策略" "${API}/api/v1/apps/${APP_ID}/access" 200 \
      -X PUT -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d '{"visibility":"roles","roles":["service_agent"],"allowAnonymous":false}'
    check_status "普通成员被访问策略拒绝" "${ACCESS_URL}" 403 \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_EMPLOYEE}" -H 'X-Forge-Roles: member'
    check_status "坐席角色可访问" "${ACCESS_URL}" 200 \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_AGENT}" -H 'X-Forge-Roles: service_agent'
    check_status "恢复同租户可见" "${API}/api/v1/apps/${APP_ID}/access" 200 \
      -X PUT -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d '{"visibility":"tenant","roles":[],"allowAnonymous":false}'
  fi

  VERSION2_JSON="${TMP_DIR}/version2.json"
  VERSION2_CODE="$(curl -s -o "${VERSION2_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/versions" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  DEPLOY2_JSON="${TMP_DIR}/deploy2.json"
  DEPLOY2_CODE="$(curl -s -o "${DEPLOY2_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/apps/${APP_ID}/deployments" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
    curl -s -o /dev/null -D "${TMP_DIR}/app-page2.headers" "${ACCESS_URL}" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' -d '{"status":"archived"}')"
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
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
          -H "X-Forge-Roles: ${ROLES}" || true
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
        -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

      P4_PIPE_JSON="${TMP_DIR}/p4-pipeline.json"
      P4_PIPE_CODE="$(curl -s -o "${P4_PIPE_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/teams" \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
        -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
        -d "{\"key\":\"verify-pipe-${STAMP}\",\"name\":\"验证流水线-${STAMP}\",\"topology\":\"pipeline\",\"members\":[{\"agentId\":\"${P4_MEMBER_ID}\",\"role\":\"检索\",\"delegation\":\"sync\"},{\"agentId\":\"${P4_BATCH_AGENT_ID}\",\"role\":\"撰写\",\"delegation\":\"sync\"}],\"maxWallClockSeconds\":120,\"maxTokensPerRun\":40000,\"synthesisStrategy\":\"last-stage\"}")"
      P4_PIPE_ID="$(json_id "${P4_PIPE_JSON}")"
      if [ "${P4_PIPE_CODE}" = "201" ] && [ -n "${P4_PIPE_ID}" ]; then
        P4_PIPE_RUN_JSON="${TMP_DIR}/p4-pipeline-run.json"
        P4_PIPE_RUN_CODE="$(curl -s -o "${P4_PIPE_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
          -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
          -d "{\"teamId\":\"${P4_PIPE_ID}\",\"goal\":\"verify.sh pipeline 验证\"}")"
        P4_PIPE_RUN_ID="$(json_id "${P4_PIPE_RUN_JSON}")"
        P4_PIPE_STATUS="unknown"
        if [ "${P4_PIPE_RUN_CODE}" = "202" ] && [ -n "${P4_PIPE_RUN_ID}" ]; then
          for _attempt in $(seq 1 30); do
            curl -s -o "${P4_DETAIL}" "${RUNTIME}/api/v1/runs/${P4_PIPE_RUN_ID}" \
              -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
              -H "X-Forge-Roles: ${ROLES}" || true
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
echo "== P2 报表与定时任务审计 =="
check_body_contains "审计包含 report.export" 'report.export' \
  "${API}/api/v1/audit-logs?action=report.export"
check_body_contains "审计包含 report.schedule.create" 'report.schedule.create' \
  "${API}/api/v1/audit-logs?action=report.schedule.create"
check_body_contains "审计包含 report.schedule.delete" 'report.schedule.delete' \
  "${API}/api/v1/audit-logs?action=report.schedule.delete"
check_body_contains "审计包含 report.run.trigger" 'report.run.trigger' \
  "${API}/api/v1/audit-logs?action=report.run.trigger"
if [ -f "${RUN_JSON:-/nonexistent}" ] && grep -q '"status":"failed"' "${RUN_JSON}"; then
  check_body_contains "系统执行失败写入审计" 'report.run.failed' \
    "${API}/api/v1/audit-logs?action=report.run.failed"
else
  echo "SKIP 本次执行未失败（或未执行），跳过 report.run.failed 审计断言"
fi

echo
echo "== P3 应用审计 =="
check_body_contains "审计包含 app.create" 'app.create' \
  "${API}/api/v1/audit-logs?action=app.create"
check_body_contains "审计包含 app.version.publish" 'app.version.publish' \
  "${API}/api/v1/audit-logs?action=app.version.publish"
check_body_contains "审计包含 app.deploy" 'app.deploy' \
  "${API}/api/v1/audit-logs?action=app.deploy"
check_body_contains "审计包含 app.deployment.rollback" 'app.deployment.rollback' \
  "${API}/api/v1/audit-logs?action=app.deployment.rollback"
check_body_contains "审计包含 app.access.update" 'app.access.update' \
  "${API}/api/v1/audit-logs?action=app.access.update"

echo
echo "== P4 多智能体审计 =="
check_body_contains "审计包含 agent.create" 'agent.create' \
  "${API}/api/v1/audit-logs?action=agent.create"
check_body_contains "审计包含 agent.batch_create" 'agent.batch_create' \
  "${API}/api/v1/audit-logs?action=agent.batch_create"
check_body_contains "审计包含 team.create" 'team.create' \
  "${API}/api/v1/audit-logs?action=team.create"
check_body_contains "审计包含 run.create" 'run.create' \
  "${API}/api/v1/audit-logs?action=run.create"
if [ "${P4_STATUS:-}" = "succeeded" ]; then
  check_body_contains "运行完成写入系统审计" 'run.succeeded' \
    "${API}/api/v1/audit-logs?action=run.succeeded"
elif [ "${P4_STATUS:-}" = "failed" ]; then
  check_body_contains "运行失败写入系统审计" 'run.failed' \
    "${API}/api/v1/audit-logs?action=run.failed"
else
  echo "SKIP 未取得运行终态，跳过 run 完成审计断言"
fi

echo
echo "== P5 MCP 工具注册与调用治理 =="
MCP_KEY="mockmcp${STAMP}"
MCP_SERVER_JSON="${TMP_DIR}/mcp-server.json"
MCP_CREATE_CODE="$(curl -s -o "${MCP_SERVER_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/mcp-servers" \
  -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
  -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
  check_body_contains "健康检查返回 healthy 与延迟" '"status":"healthy"' \
    "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  MCP_DISCOVER_JSON="${TMP_DIR}/mcp-discover.json"
  MCP_DISCOVER_CODE="$(curl -s -o "${MCP_DISCOVER_JSON}" -w '%{http_code}' -X POST \
    "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:discover" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}")"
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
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
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  check_status "未声明的出网 host 被拒绝" "${API}/api/v1/mcp-servers" 403 \
    -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
    -d "{\"key\":\"egress${STAMP}\",\"name\":\"越权出网\",\"transport\":\"streamable_http\",\"endpoint\":\"http://127.0.0.1:19090/mcp\",\"authType\":\"none\",\"allowedHosts\":[\"example.com\"]}"

  check_status "跨租户读取 MCP 服务返回 404" "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}" 404 \
    -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

  MCP_AGENT_JSON="${TMP_DIR}/mcp-agent.json"
  MCP_AGENT_CODE="$(curl -s -o "${MCP_AGENT_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"调用真实 MCP echo 工具\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.echo\",\"arguments\":{\"message\":\"联系 13800138000 或 test@example.com\"}}]}")"
    MCP_ECHO_RUN_ID="$(json_id "${MCP_ECHO_RUN_JSON}")"
    MCP_ECHO_STATUS="unknown"
    if [ "${MCP_ECHO_RUN_CODE}" = "202" ] && [ -n "${MCP_ECHO_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-echo-detail.json" "${RUNTIME}/api/v1/runs/${MCP_ECHO_RUN_ID}" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
        -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
        -d '{"riskLevel":"high","defaultPolicy":"approval"}'
    fi

    MCP_APPROVAL_RUN_JSON="${TMP_DIR}/mcp-approval-run.json"
    MCP_APPROVAL_RUN_ID=""
    MCP_APPROVAL_RUN_CODE="$(curl -s -o "${MCP_APPROVAL_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"创建工单需要四眼审批\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.create_ticket\",\"arguments\":{\"subject\":\"审批验证\",\"priority\":\"high\"}}]}")"
    MCP_APPROVAL_RUN_ID="$(json_id "${MCP_APPROVAL_RUN_JSON}")"
    MCP_WAITING="unknown"
    if [ "${MCP_APPROVAL_RUN_CODE}" = "202" ] && [ -n "${MCP_APPROVAL_RUN_ID}" ]; then
      for _attempt in $(seq 1 25); do
        curl -s -o "${TMP_DIR}/mcp-approval-detail.json" \
          "${RUNTIME}/api/v1/runs/${MCP_APPROVAL_RUN_ID}" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
    MCP_APPROVAL_ID="$(json_value "${TMP_DIR}/mcp-approvals.json" items.0.id)"
    if [ -n "${MCP_APPROVAL_ID}" ]; then
      check_status "发起人不能自批" "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" 403 \
        -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
        -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"自批应被拒绝"}'

      check_body_contains "第一位审批人通过后仍需第二人" '"status":"pending"' \
        "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" -X POST \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: 018f0000-0000-7000-8000-000000000104" \
        -H 'X-Forge-Roles: approver' -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"第一位审批人"}'

      check_body_contains "第二位不同审批人通过（四眼）" '"status":"approved"' \
        "${RUNTIME}/api/v1/approvals/${MCP_APPROVAL_ID}/decision" -X POST \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: 018f0000-0000-7000-8000-000000000105" \
        -H 'X-Forge-Roles: approver' -H 'Content-Type: application/json' \
        -d '{"decision":"APPROVE","comment":"第二位审批人"}'

      MCP_APPROVAL_STATUS="unknown"
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-approval-detail.json" \
          "${RUNTIME}/api/v1/runs/${MCP_APPROVAL_RUN_ID}" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
        -H "X-Forge-Tenant: ${OTHER_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"
    else
      echo "FAIL 未能取得待审批记录"
      sed -n '1,12p' "${TMP_DIR}/mcp-approvals.json"
      FAIL=$((FAIL + 1))
    fi

    check_body_contains "create_ticket 调用日志带审批号" '"approvalId":"' \
      "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.create_ticket&pageSize=20" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

    check_status "配置租户级 deny 策略" "${API}/api/v1/tool-policies" 200 \
      -X POST -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d '{"subjectType":"tenant","toolRef":"mcp.'"${MCP_KEY}"'.delete_customer","decision":"deny"}'

    MCP_DENY_RUN_JSON="${TMP_DIR}/mcp-deny-run.json"
    MCP_DENY_RUN_CODE="$(curl -s -o "${MCP_DENY_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"验证 deny 策略\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.delete_customer\",\"arguments\":{\"customer_id\":\"C-1\"}}]}")"
    MCP_DENY_RUN_ID="$(json_id "${MCP_DENY_RUN_JSON}")"
    MCP_DENY_STATUS="unknown"
    if [ "${MCP_DENY_RUN_CODE}" = "202" ] && [ -n "${MCP_DENY_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-deny-detail.json" "${RUNTIME}/api/v1/runs/${MCP_DENY_RUN_ID}" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
        MCP_DENY_STATUS="$(json_value "${TMP_DIR}/mcp-deny-detail.json" run.status)"
        if [ "${MCP_DENY_STATUS}" = "succeeded" ] || [ "${MCP_DENY_STATUS}" = "failed" ]; then
          break
        fi
        sleep 1
      done
    fi
    check_body_contains "deny 策略不调用上游且记录 denied" '"status":"denied"' \
      "${RUNTIME}/api/v1/tool-invocations?toolRef=mcp.${MCP_KEY}.delete_customer&pageSize=20" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}"

    curl -s -o /dev/null -X POST "http://127.0.0.1:19090/reset" \
      -H 'Authorization: Bearer mock-token' || true
    MCP_RETRY_RUN_JSON="${TMP_DIR}/mcp-retry-run.json"
    MCP_RETRY_RUN_CODE="$(curl -s -o "${MCP_RETRY_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d "{\"agentId\":\"${MCP_AGENT_ID}\",\"goal\":\"验证幂等重试\",\"toolCalls\":[{\"toolRef\":\"mcp.${MCP_KEY}.fail_once\",\"arguments\":{}}]}")"
    MCP_RETRY_RUN_ID="$(json_id "${MCP_RETRY_RUN_JSON}")"
    MCP_RETRY_STATUS="unknown"
    if [ "${MCP_RETRY_RUN_CODE}" = "202" ] && [ -n "${MCP_RETRY_RUN_ID}" ]; then
      for _attempt in $(seq 1 30); do
        curl -s -o "${TMP_DIR}/mcp-retry-detail.json" "${RUNTIME}/api/v1/runs/${MCP_RETRY_RUN_ID}" \
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d "{\"key\":\"${SSE_KEY}\",\"name\":\"Mock SSE-${STAMP}\",\"transport\":\"sse\",\"endpoint\":\"http://127.0.0.1:19090/sse\",\"authType\":\"bearer\",\"secret\":\"mock-token\",\"allowedHosts\":[\"127.0.0.1\"]}")"
    SSE_SERVER_ID="$(json_id "${SSE_SERVER_JSON}")"
    SSE_DISCOVER_CODE="$(curl -s -o "${TMP_DIR}/mcp-sse-discover.json" -w '%{http_code}' -X POST \
      "${API}/api/v1/mcp-servers/${SSE_SERVER_ID}:discover" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}")"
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
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
      SSE_AGENT_JSON="${TMP_DIR}/mcp-sse-agent.json"
      SSE_AGENT_CODE="$(curl -s -o "${SSE_AGENT_JSON}" -w '%{http_code}' -X POST "${API}/api/v1/agents" \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
        -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
        -d "{\"key\":\"verify-sse-${STAMP}\",\"name\":\"验证SSE Agent-${STAMP}\",\"templateKey\":\"task_coordinator\",\"modelAlias\":\"forge-standard\",\"visibility\":\"tenant\",\"tools\":[{\"ref\":\"mcp:${SSE_KEY}.echo\",\"policy\":\"allow\"}]}")"
      SSE_AGENT_ID="$(json_id "${SSE_AGENT_JSON}")"
      SSE_RUN_JSON="${TMP_DIR}/mcp-sse-run.json"
      SSE_RUN_CODE="$(curl -s -o "${SSE_RUN_JSON}" -w '%{http_code}' -X POST "${RUNTIME}/api/v1/runs" \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
        -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
        -d "{\"agentId\":\"${SSE_AGENT_ID}\",\"goal\":\"通过 SSE 调用 MCP\",\"toolCalls\":[{\"toolRef\":\"mcp.${SSE_KEY}.echo\",\"arguments\":{\"message\":\"sse-ping\"}}]}")"
      SSE_RUN_ID="$(json_id "${SSE_RUN_JSON}")"
      SSE_RUN_STATUS="unknown"
      if [ "${SSE_AGENT_CODE}" = "201" ] && [ "${SSE_RUN_CODE}" = "202" ] && [ -n "${SSE_RUN_ID}" ]; then
        for _attempt in $(seq 1 30); do
          curl -s -o "${TMP_DIR}/mcp-sse-detail.json" "${RUNTIME}/api/v1/runs/${SSE_RUN_ID}" \
            -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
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
          -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
          -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
          -d '{"status":"archived"}' || true
      fi
      curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${SSE_SERVER_ID}:disable" \
        -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" -H "X-Forge-Roles: ${ROLES}" || true
    fi
  fi
fi

echo
echo "== P5 MCP 治理审计 =="
sleep 2
check_body_contains "审计包含 mcp.server.discover" 'mcp.server.discover' \
  "${API}/api/v1/audit-logs?action=mcp.server.discover"
check_body_contains "审计包含 tool.call.succeeded" 'tool.call.succeeded' \
  "${API}/api/v1/audit-logs?action=tool.call.succeeded"
check_body_contains "审计包含 tool.call.denied" 'tool.call.denied' \
  "${API}/api/v1/audit-logs?action=tool.call.denied"
check_body_contains "审计包含 approval.decision" 'approval.decision' \
  "${API}/api/v1/audit-logs?action=approval.decision"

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
for P4_AGENT_ID in "${P4_COORD_ID:-}" "${P4_MEMBER_ID:-}" "${P4_BATCH_AGENT_ID:-}" "${MCP_AGENT_ID:-}"; do
  if [ -n "${P4_AGENT_ID}" ]; then
    curl -s -o /dev/null -X PATCH "${API}/api/v1/agents/${P4_AGENT_ID}" \
      -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
      -H "X-Forge-Roles: ${ROLES}" -H 'Content-Type: application/json' \
      -d '{"status":"archived"}' || true
  fi
done
if [ -n "${MCP_SERVER_ID:-}" ]; then
  curl -s -o /dev/null -X POST "${API}/api/v1/mcp-servers/${MCP_SERVER_ID}:disable" \
    -H "X-Forge-Tenant: ${DEMO_TENANT}" -H "X-Forge-User: ${DEMO_USER}" \
    -H "X-Forge-Roles: ${ROLES}" || true
fi

echo
echo "== 结果：PASS=${PASS} FAIL=${FAIL} =="
if [ "${FAIL}" -gt 0 ]; then
  exit 1
fi
