package com.forge.common.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 最小 MCP 客户端：JSON-RPC 2.0 over Streamable HTTP 或旧版 HTTP+SSE。
 *
 * <p>只实现注册/调用需要的 initialize、tools/list、tools/call；不引入第三方 MCP SDK，
 * 便于审计协议行为与出网控制。错误按网络/协议/上游三类暴露稳定 code。
 */
public final class McpProtocolClient {

    private static final String PROTOCOL_VERSION = "2025-06-18";

    private final ObjectMapper json;
    private final HttpClient httpClient;
    private final AtomicInteger ids = new AtomicInteger(1);

    public McpProtocolClient(ObjectMapper json, Duration connectTimeout) {
        this.json = json;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public record McpToolDefinition(
            String name,
            String title,
            String description,
            JsonNode inputSchema,
            JsonNode outputSchema,
            Map<String, Object> annotations) {

        public boolean readOnly() {
            return Boolean.TRUE.equals(annotations.get("readOnlyHint"));
        }

        public boolean destructive() {
            return Boolean.TRUE.equals(annotations.get("destructiveHint"));
        }

        public boolean idempotent() {
            return readOnly() || Boolean.TRUE.equals(annotations.get("idempotentHint"));
        }
    }

    public record McpCallResult(JsonNode result, String raw, long elapsedMs) {
    }

    public record McpHealth(boolean healthy, long latencyMs, int toolCount, String error) {
    }

    public List<McpToolDefinition> listTools(String transport, String endpoint,
                                            Map<String, String> headers, Duration timeout) {
        Session session = open(transport, endpoint, headers, timeout);
        try {
            session.initialize();
            JsonNode result = session.rpc("tools/list", Map.of(), timeout);
            return parseTools(result);
        } finally {
            session.close();
        }
    }

    public McpCallResult callTool(String transport, String endpoint, Map<String, String> headers,
                                  String toolName, Map<String, Object> arguments, Duration timeout) {
        Session session = open(transport, endpoint, headers, timeout);
        try {
            session.initialize();
            long started = System.currentTimeMillis();
            JsonNode result = session.rpc("tools/call",
                    Map.of("name", toolName, "arguments", arguments == null ? Map.of() : arguments),
                    timeout);
            long elapsed = System.currentTimeMillis() - started;
            return new McpCallResult(result, write(result), elapsed);
        } finally {
            session.close();
        }
    }

    public McpHealth health(String transport, String endpoint, Map<String, String> headers,
                            Duration timeout) {
        long started = System.currentTimeMillis();
        try {
            List<McpToolDefinition> tools = listTools(transport, endpoint, headers, timeout);
            return new McpHealth(true, System.currentTimeMillis() - started, tools.size(), null);
        } catch (RuntimeException ex) {
            return new McpHealth(false, System.currentTimeMillis() - started, 0, ex.getMessage());
        }
    }

    private List<McpToolDefinition> parseTools(JsonNode result) {
        List<McpToolDefinition> tools = new ArrayList<>();
        JsonNode items = result == null ? null : result.get("tools");
        if (items == null || !items.isArray()) {
            return tools;
        }
        for (JsonNode item : items) {
            String name = item.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            Map<String, Object> annotations = new LinkedHashMap<>();
            JsonNode annotationNode = item.get("annotations");
            if (annotationNode != null && annotationNode.isObject()) {
                annotationNode.fields().forEachRemaining(entry ->
                        annotations.put(entry.getKey(), toJava(entry.getValue())));
            }
            tools.add(new McpToolDefinition(
                    name,
                    item.path("title").asText(null),
                    item.path("description").asText(""),
                    item.get("inputSchema"),
                    item.get("outputSchema"),
                    annotations));
        }
        return tools;
    }

    private Object toJava(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        return json.convertValue(node, Map.class);
    }

    private Session open(String transport, String endpoint, Map<String, String> headers,
                         Duration timeout) {
        if (!"streamable_http".equals(transport) && !"sse".equals(transport)) {
            throw new McpTransportException("MCP_TRANSPORT_UNSUPPORTED", false,
                    "不支持的 MCP transport：" + transport);
        }
        return new Session(transport, URI.create(endpoint), headers == null ? Map.of() : headers, timeout);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new McpTransportException("MCP_SERIALIZE_FAILED", false, "MCP 报文序列化失败");
        }
    }

    /** 一次 MCP 会话：Streamable HTTP 每个请求独立；SSE 保持 GET 流并复用 message endpoint。 */
    private final class Session implements Closeable {
        private final String transport;
        private final URI endpoint;
        private final Map<String, String> headers;
        private final Duration timeout;
        private SseStream sse;
        private URI messageEndpoint;

        Session(String transport, URI endpoint, Map<String, String> headers, Duration timeout) {
            this.transport = transport;
            this.endpoint = endpoint;
            this.headers = headers;
            this.timeout = timeout;
        }

        void initialize() {
            JsonNode result = rpc("initialize", Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "forge", "version", "0.1.0")), timeout);
            if (result == null) {
                throw new McpTransportException("MCP_INIT_FAILED", true, "MCP initialize 返回为空");
            }
            try {
                notify("notifications/initialized", Map.of());
            } catch (RuntimeException ignored) {
                // 部分 Server 不接受 initialized 通知，不阻断后续调用。
            }
        }

        JsonNode rpc(String method, Object params, Duration callTimeout) {
            int id = ids.getAndIncrement();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("jsonrpc", "2.0");
            body.put("id", id);
            body.put("method", method);
            body.put("params", params == null ? Map.of() : params);
            if ("sse".equals(transport)) {
                return sseRpc(body, id, callTimeout);
            }
            return streamableRpc(body, id, callTimeout);
        }

        void notify(String method, Object params) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("jsonrpc", "2.0");
            body.put("method", method);
            body.put("params", params == null ? Map.of() : params);
            if ("sse".equals(transport)) {
                ensureSse(callTimeout());
                closeQuietly(postJson(messageEndpoint, body, callTimeout(), false).body());
                return;
            }
            closeQuietly(postJson(endpoint, body, callTimeout(), false).body());
        }

        private JsonNode streamableRpc(Map<String, Object> body, int id, Duration callTimeout) {
            HttpResponse<InputStream> response = postJson(endpoint, body, callTimeout, true);
            String contentType = response.headers().firstValue("content-type").orElse("");
            if (contentType.contains("text/event-stream")) {
                try (SseStream stream = new SseStream(response.body())) {
                    return readUntilId(stream, id, callTimeout);
                }
            }
            String text = readAll(response.body());
            return parseResponse(text, id);
        }

        private JsonNode sseRpc(Map<String, Object> body, int id, Duration callTimeout) {
            ensureSse(callTimeout);
            postJson(messageEndpoint, body, callTimeout, false);
            return readUntilId(sse, id, callTimeout);
        }

        private void ensureSse(Duration callTimeout) {
            if (sse != null && messageEndpoint != null) {
                return;
            }
            HttpRequest request = baseRequest(endpoint)
                    .header("Accept", "text/event-stream")
                    .GET()
                    .build();
            try {
                HttpResponse<InputStream> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() / 100 != 2) {
                    throw new McpTransportException("MCP_HTTP_ERROR", true,
                            "MCP SSE 连接返回 HTTP " + response.statusCode());
                }
                sse = new SseStream(response.body());
                long deadline = System.nanoTime() + callTimeout.toNanos();
                while (System.nanoTime() < deadline) {
                    SseEvent event = sse.next(callTimeout);
                    if (event == null) {
                        break;
                    }
                    if ("endpoint".equals(event.event())) {
                        String target = event.data().trim();
                        if (target.isEmpty()) {
                            throw new McpTransportException("MCP_SSE_ENDPOINT_MISSING", true,
                                    "MCP SSE 未返回 message endpoint");
                        }
                        messageEndpoint = endpoint.resolve(target);
                        return;
                    }
                }
                throw new McpTransportException("MCP_SSE_ENDPOINT_TIMEOUT", true,
                        "等待 MCP SSE endpoint 超时");
            } catch (McpTransportException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new McpTransportException("MCP_SSE_CONNECT_FAILED", true,
                        "MCP SSE 连接失败：" + ex.getMessage());
            }
        }

        private JsonNode readUntilId(SseStream stream, int id, Duration callTimeout) {
            long deadline = System.nanoTime() + callTimeout.toNanos();
            while (System.nanoTime() < deadline) {
                SseEvent event = stream.next(callTimeout);
                if (event == null) {
                    throw new McpTransportException("MCP_SSE_CLOSED", true, "MCP SSE 流已关闭");
                }
                if (event.data() == null || event.data().isBlank()) {
                    continue;
                }
                JsonNode node = readTree(event.data());
                if (node != null && node.path("id").asInt(-1) == id) {
                    return unwrap(node);
                }
            }
            throw new McpTransportException("MCP_TIMEOUT", true, "等待 MCP 响应超时");
        }

        private HttpResponse<InputStream> postJson(URI uri, Object body, Duration callTimeout,
                                                   boolean acceptSse) {
            HttpRequest.Builder builder = baseRequest(uri)
                    .header("Content-Type", "application/json")
                    .header("Accept", acceptSse ? "application/json, text/event-stream" : "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8));
            try {
                HttpResponse<InputStream> response =
                        httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                if (response.statusCode() == 401 || response.statusCode() == 403) {
                    throw new McpTransportException("MCP_UNAUTHORIZED", false,
                            "MCP 认证失败（HTTP " + response.statusCode() + "）");
                }
                if (response.statusCode() / 100 != 2) {
                    throw new McpTransportException("MCP_HTTP_ERROR", response.statusCode() >= 500,
                            "MCP 调用返回 HTTP " + response.statusCode());
                }
                return response;
            } catch (McpTransportException ex) {
                throw ex;
            } catch (java.net.http.HttpTimeoutException ex) {
                throw new McpTransportException("MCP_TIMEOUT", true, "MCP 调用超时");
            } catch (Exception ex) {
                throw new McpTransportException("MCP_CONNECT_FAILED", true,
                        "MCP 连接失败：" + ex.getMessage());
            }
        }

        private HttpRequest.Builder baseRequest(URI uri) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(callTimeout());
            headers.forEach(builder::header);
            return builder;
        }

        private Duration callTimeout() {
            return timeout;
        }

        private JsonNode parseResponse(String text, int id) {
            JsonNode node = readTree(text);
            if (node == null) {
                throw new McpTransportException("MCP_INVALID_RESPONSE", true, "MCP 返回非 JSON 内容");
            }
            if (node.path("id").asInt(-1) != id) {
                throw new McpTransportException("MCP_ID_MISMATCH", true, "MCP 响应 id 不匹配");
            }
            return unwrap(node);
        }

        private JsonNode unwrap(JsonNode node) {
            JsonNode error = node.get("error");
            if (error != null && !error.isNull()) {
                String message = error.path("message").asText("MCP 上游返回错误");
                throw new McpTransportException("MCP_UPSTREAM_ERROR", false, message);
            }
            return node.get("result");
        }

        private JsonNode readTree(String text) {
            try {
                return json.readTree(text);
            } catch (Exception ex) {
                return null;
            }
        }

        private String readAll(InputStream stream) {
            try (InputStream input = stream) {
                return new String(input.readAllBytes(), StandardCharsets.UTF_8);
            } catch (Exception ex) {
                throw new McpTransportException("MCP_READ_FAILED", true, "读取 MCP 响应失败");
            }
        }

        @Override
        public void close() {
            if (sse != null) {
                sse.close();
            }
        }
    }

    private record SseEvent(String event, String data) {
    }

    private static void closeQuietly(InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (Exception ignored) {
            // 关闭失败不影响协议结果。
        }
    }

    /** 独立线程读 SSE 行，主线程按 deadline 轮询，避免网络流无限阻塞。 */
    private static final class SseStream implements Closeable {
        private static final String END = "\u0000END";
        private final InputStream input;
        private final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private final Thread reader;

        SseStream(InputStream input) {
            this.input = input;
            this.reader = new Thread(() -> {
                try (BufferedReader bufferedReader =
                             new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = bufferedReader.readLine()) != null) {
                        lines.offer(line);
                    }
                } catch (Exception ignored) {
                    // 关闭或连接中断都通过 END 通知主线程。
                } finally {
                    lines.offer(END);
                }
            }, "mcp-sse-reader");
            this.reader.setDaemon(true);
            this.reader.start();
        }

        SseEvent next(Duration timeout) {
            String event = "message";
            StringBuilder data = new StringBuilder();
            long deadline = System.nanoTime() + timeout.toNanos();
            try {
                while (System.nanoTime() < deadline) {
                    String line = lines.poll(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
                    if (line == null) {
                        return null;
                    }
                    if (END.equals(line)) {
                        return null;
                    }
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            return new SseEvent(event, data.toString());
                        }
                        event = "message";
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    int separator = line.indexOf(':');
                    String field = separator >= 0 ? line.substring(0, separator) : line;
                    String value = separator >= 0 ? line.substring(separator + 1) : "";
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    if ("event".equals(field)) {
                        event = value;
                    } else if ("data".equals(field)) {
                        if (data.length() > 0) {
                            data.append('\n');
                        }
                        data.append(value);
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }

        @Override
        public void close() {
            try {
                input.close();
            } catch (Exception ignored) {
                // 忽略关闭异常。
            }
            reader.interrupt();
        }
    }
}
