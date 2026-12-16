#!/usr/bin/env python3
"""本地 mock MCP Server（仅用于联调，不进入产品运行时）。

支持：
- Streamable HTTP: POST /mcp，JSON-RPC 2.0；Accept 含 text/event-stream 时返回 SSE。
- 旧版 HTTP+SSE: GET /sse 返回 endpoint 事件，POST /messages 发送 JSON-RPC，响应回流 SSE。
- 强制 Bearer mock-token，用于验证凭据托管确实注入请求，而不是伪造成功。
"""
import json
import queue
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

PORT = 19090
TOKEN = "mock-token"
SESSIONS = {}
COUNTS = {"echo": 0, "create_ticket": 0, "delete_customer": 0, "fail_once": 0}
LOCK = threading.Lock()


def tool_defs():
    return [
        {
            "name": "echo",
            "title": "Echo",
            "description": "回显输入内容，用于验证真实 MCP 调用链。",
            "inputSchema": {
                "type": "object",
                "properties": {"message": {"type": "string", "minLength": 1, "maxLength": 500}},
                "required": ["message"],
                "additionalProperties": False,
            },
            "annotations": {"readOnlyHint": True, "idempotentHint": True},
        },
        {
            "name": "create_ticket",
            "title": "Create ticket",
            "description": "创建一个工单；写操作默认需要人工审批。",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "subject": {"type": "string", "minLength": 1, "maxLength": 200},
                    "priority": {"type": "string", "enum": ["low", "normal", "high"]},
                },
                "required": ["subject"],
                "additionalProperties": False,
            },
            "annotations": {"readOnlyHint": False, "destructiveHint": False, "idempotentHint": False},
        },
        {
            "name": "delete_customer",
            "title": "Delete customer",
            "description": "危险写操作，策略默认拒绝。",
            "inputSchema": {
                "type": "object",
                "properties": {"customer_id": {"type": "string", "minLength": 1}},
                "required": ["customer_id"],
                "additionalProperties": False,
            },
            "annotations": {"readOnlyHint": False, "destructiveHint": True, "idempotentHint": False},
        },
        {
            "name": "fail_once",
            "title": "Fail once",
            "description": "第一次调用返回 503，用于验证幂等重试。",
            "inputSchema": {"type": "object", "properties": {}},
            "annotations": {"readOnlyHint": True, "idempotentHint": True},
        },
    ]


def rpc_result(req):
    method = req.get("method")
    params = req.get("params") or {}
    if method == "initialize":
        return {
            "protocolVersion": "2025-06-18",
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": "forge-mock-mcp", "version": "0.1.0"},
        }
    if method == "notifications/initialized":
        return None
    if method == "tools/list":
        return {"tools": tool_defs()}
    if method != "tools/call":
        return {"__error__": {"code": -32601, "message": "method not found"}}
    name = params.get("name")
    args = params.get("arguments") or {}
    if name == "echo":
        with LOCK:
            COUNTS["echo"] += 1
            count = COUNTS["echo"]
        if not isinstance(args.get("message"), str) or not args["message"]:
            return {"__error__": {"code": -32602, "message": "message 必填"}}
        payload = {"ok": True, "echo": args["message"], "callCount": count,
                   "server": "forge-mock-mcp"}
        return {"content": [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}],
                "structuredContent": payload}
    if name == "create_ticket":
        with LOCK:
            COUNTS["create_ticket"] += 1
            count = COUNTS["create_ticket"]
        ticket = {"ok": True, "ticketId": f"T-{count:04d}", "subject": args.get("subject"),
                  "priority": args.get("priority", "normal")}
        return {"content": [{"type": "text", "text": json.dumps(ticket, ensure_ascii=False)}],
                "structuredContent": ticket}
    if name == "delete_customer":
        with LOCK:
            COUNTS["delete_customer"] += 1
        return {"isError": True,
                "content": [{"type": "text", "text": "delete_customer 在 mock 中禁止执行"}]}
    if name == "fail_once":
        with LOCK:
            COUNTS["fail_once"] += 1
            count = COUNTS["fail_once"]
        if count == 1:
            return {"__http_error__": 503}
        payload = {"ok": True, "retried": True, "callCount": count}
        return {"content": [{"type": "text", "text": json.dumps(payload, ensure_ascii=False)}],
                "structuredContent": payload}
    return {"__error__": {"code": -32602, "message": "unknown tool: " + str(name)}}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        print("[mock-mcp] " + fmt % args, flush=True)

    def authorized(self):
        auth = self.headers.get("Authorization", "")
        api_key = self.headers.get("X-API-Key", "")
        return auth == f"Bearer {TOKEN}" or api_key == TOKEN

    def json_response(self, status, body):
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self.json_response(200, {"status": "ok", "service": "forge-mock-mcp"})
            return
        if parsed.path == "/sse":
            if not self.authorized():
                self.json_response(401, {"error": "unauthorized"})
                return
            session_id = uuid.uuid4().hex
            events = queue.Queue()
            SESSIONS[session_id] = events
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "keep-alive")
            self.end_headers()
            endpoint = f"/messages?sessionId={session_id}"
            self.wfile.write(f"event: endpoint\ndata: {endpoint}\n\n".encode("utf-8"))
            self.wfile.flush()
            try:
                while True:
                    try:
                        item = events.get(timeout=15)
                    except queue.Empty:
                        self.wfile.write(b": keepalive\n\n")
                        self.wfile.flush()
                        continue
                    if item is None:
                        break
                    self.wfile.write(f"event: message\ndata: {json.dumps(item)}\n\n".encode("utf-8"))
                    self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                pass
            finally:
                SESSIONS.pop(session_id, None)
            return
        self.json_response(404, {"error": "not found"})

    def do_POST(self):
        parsed = urlparse(self.path)
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length else b"{}"
        try:
            req = json.loads(raw.decode("utf-8"))
        except Exception:
            self.json_response(400, {"error": "invalid json"})
            return

        if parsed.path == "/messages":
            if not self.authorized():
                self.json_response(401, {"error": "unauthorized"})
                return
            session_id = (parse_qs(parsed.query).get("sessionId") or [""])[0]
            events = SESSIONS.get(session_id)
            if events is None:
                self.json_response(404, {"error": "session not found"})
                return
            if "id" in req:
                result = rpc_result(req)
                if result is None:
                    self.json_response(202, {"accepted": True})
                    return
                if "__error__" in result:
                    response = {"jsonrpc": "2.0", "id": req["id"], "error": result["__error__"]}
                else:
                    response = {"jsonrpc": "2.0", "id": req["id"], "result": result}
                events.put(response)
                self.json_response(202, {"accepted": True})
            else:
                rpc_result(req)
                self.json_response(202, {"accepted": True})
            return

        if parsed.path == "/reset":
            if not self.authorized():
                self.json_response(401, {"error": "unauthorized"})
                return
            with LOCK:
                for key in COUNTS:
                    COUNTS[key] = 0
            self.json_response(200, {"reset": True})
            return
        if parsed.path != "/mcp":
            self.json_response(404, {"error": "not found"})
            return
        if not self.authorized():
            self.json_response(401, {"error": "unauthorized"})
            return
        if "id" not in req:
            rpc_result(req)
            self.json_response(202, {"accepted": True})
            return
        result = rpc_result(req)
        if result is not None and "__http_error__" in result:
            self.json_response(result["__http_error__"], {"error": "temporary failure"})
            return
        if result is not None and "__error__" in result:
            response = {"jsonrpc": "2.0", "id": req["id"], "error": result["__error__"]}
        else:
            response = {"jsonrpc": "2.0", "id": req["id"], "result": result}
        if "text/event-stream" in self.headers.get("Accept", ""):
            payload = json.dumps(response, ensure_ascii=False)
            body = f"event: message\ndata: {payload}\n\n".encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        self.json_response(200, response)


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print(f"[mock-mcp] listening on http://127.0.0.1:{PORT} token={TOKEN}", flush=True)
    server.serve_forever()
