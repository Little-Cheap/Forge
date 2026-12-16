package com.forge.runtime.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forge.common.config.ForgeProperties;
import com.forge.common.mcp.McpProtocolClient;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.mcp.McpDtos.ToolBindingView;
import com.forge.runtime.approval.ApprovalService;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.tool.McpToolExecutor;
import com.forge.runtime.tool.ToolBindingClient;
import com.forge.runtime.tool.ToolInvocationRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 运行时的「Mock 模型 + 本地 Mock MCP 服务」联动测试：
 * 模型通过 HTTP 返回 tool_calls → 运行时按策略/审批执行 MCP 工具 → 结果回传模型 → 模型给出最终答复。
 *
 * <p>模型服务与 MCP 服务都是 JDK 内置 HttpServer 的本地桩，不依赖外部进程与数据库；
 * 这样既能验证运行时对 OpenAI 协议的真实序列化/解析，也能验证工具结果确实进入了下一轮上下文。
 */
class AgentToolLoopHttpTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer modelServer;
    private HttpServer mcpServer;
    private String gatewayBaseUrl;
    private String mcpEndpoint;
    private final AtomicInteger upstreamCalls = new AtomicInteger();
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final AtomicInteger toolDefsSeen = new AtomicInteger();
    private final AtomicInteger assistantToolRounds = new AtomicInteger();

    private AgentModelClient modelClient;
    private McpToolExecutor toolExecutor;
    private ToolBindingClient bindingClient;
    private ApprovalService approvals;
    private TenantContext tenant;
    private RunRepository.RunRow run;
    private UUID runId;

    @BeforeEach
    void setUp() throws IOException {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/v1/chat/completions", this::handleModel);
        modelServer.start();
        gatewayBaseUrl = "http://127.0.0.1:" + modelServer.getAddress().getPort();

        mcpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcpServer.createContext("/mcp", this::handleMcp);
        mcpServer.start();
        mcpEndpoint = "http://127.0.0.1:" + mcpServer.getAddress().getPort() + "/mcp";

        ForgeProperties properties = new ForgeProperties("local", "forge-runtime",
                new ForgeProperties.Auth(ForgeProperties.Auth.Mode.dev),
                new ForgeProperties.Tenancy(UUID.randomUUID(), UUID.randomUUID(), "demo",
                        List.of("tenant_admin")),
                new ForgeProperties.Internal("local-internal-token"),
                new ForgeProperties.Audit(true, 200),
                new ForgeProperties.Gateway(gatewayBaseUrl, 3000),
                new ForgeProperties.Mcp("", 5, 10, 60, true));
        RunProperties runProperties = new RunProperties("http://localhost:8081", 2000, 5000,
                4, 8, 50, 2, 100, 3, 2, 12, 20, true);
        modelClient = new AgentModelClient(properties, runProperties);

        bindingClient = mock(ToolBindingClient.class);
        approvals = mock(ApprovalService.class);
        ToolInvocationRepository invocations = mock(ToolInvocationRepository.class);
        RunRepository runs = mock(RunRepository.class);
        AuditClient auditClient = mock(AuditClient.class);
        toolExecutor = new McpToolExecutor(bindingClient, approvals, invocations, runs,
                new McpProtocolClient(JSON, Duration.ofSeconds(2)), auditClient, properties, JSON);
        when(invocations.findByStepKey(any(), any(), anyString())).thenReturn(Optional.empty());
        when(invocations.insert(any(), any(), anyString(), anyString(), any(), anyString(),
                anyString(), any(), any(), anyString(), any()))
                .thenAnswer(invocation -> new ToolInvocationRepository.InvocationRow(
                        UUID.randomUUID(), runId, invocation.getArgument(2),
                        invocation.getArgument(3), "mock", "echo",
                        invocation.getArgument(6), null, "running", "", "{}", null, null, 0,
                        null, null, null, tenant.userId(), null, null));

        tenant = new TenantContext(UUID.randomUUID(), UUID.randomUUID(), null,
                Set.of("tenant_admin"), Set.of(), IsolationLevel.L0, "trace-test");
        runId = UUID.randomUUID();
        run = new RunRepository.RunRow(runId, tenant.tenantId(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID().toString(), null, "manual", "solo",
                "running", "{\"goal\":\"联动测试\"}", "{}", "{}", true, null, null, 0, 0, 0,
                1, 3, false, null, null, null);
    }

    @AfterEach
    void tearDown() {
        modelServer.stop(0);
        mcpServer.stop(0);
    }

    @Test
    void runsMultiRoundToolLoopAgainstLocalServices() {
        when(bindingClient.bindings(any(), any(), any()))
                .thenReturn(List.of(binding("allow")));

        AgentToolLoop.Result result = new AgentToolLoop(JSON).run(
                new AgentToolLoop.Request("你是助手", "目标：回显一段内容",
                        new AgentToolLoop.Limits(4, 4)),
                (round, messages) -> complete(messages),
                (index, call) -> invokeTool(call),
                new AgentToolLoop.Observer() {
                });

        assertTrue(result.text().startsWith("最终答复"));
        assertEquals(2, result.rounds());
        assertEquals(1, result.toolCalls());
        assertEquals(1, upstreamCalls.get(), "真实 MCP 工具应被调用一次");
        assertEquals(2, modelCalls.get(), "模型应被调用两轮");
        assertTrue(toolDefsSeen.get() > 0, "请求必须携带 tools 定义");
        assertTrue(result.mock(), "本地模型服务返回 X-Forge-Mock，运行时应标注 mock");
        assertEquals("mcp.mock.echo", result.completions().get(0).toolCalls().get(0).name());
    }

    @Test
    void resumesLoopAfterApprovalDecision() {
        when(bindingClient.bindings(any(), any(), any()))
                .thenReturn(List.of(binding("approval")));
        when(approvals.create(any(), any(), anyString(), anyString(), anyString(), anyString(),
                anyString(), anyInt(), anyList(), any(), anyString(), any(), any(), any()))
                .thenReturn(new ApprovalService.Created(UUID.randomUUID(),
                        OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)));
        when(approvals.await(any(), any(), anyInt())).thenReturn(true);

        AgentToolLoop.Result result = new AgentToolLoop(JSON).run(
                new AgentToolLoop.Request("你是助手", "目标：创建工单",
                        new AgentToolLoop.Limits(4, 4)),
                (round, messages) -> complete(messages),
                (index, call) -> invokeTool(call),
                new AgentToolLoop.Observer() {
                });

        assertTrue(result.text().startsWith("最终答复"));
        assertEquals(1, upstreamCalls.get(), "审批通过后应继续执行工具");
        assertEquals(2, modelCalls.get());
    }

    @Test
    void stopsAtRoundLimitWhenModelKeepsCallingTools() {
        when(bindingClient.bindings(any(), any(), any()))
                .thenReturn(List.of(binding("allow")));
        assistantToolRounds.set(-1000); // 让模型桩始终返回 tool_calls

        AgentToolLoop.LimitExceededException error = org.junit.jupiter.api.Assertions.assertThrows(
                AgentToolLoop.LimitExceededException.class,
                () -> new AgentToolLoop(JSON).run(
                        new AgentToolLoop.Request("你是助手", "目标：死循环",
                                new AgentToolLoop.Limits(2, 8)),
                        (round, messages) -> complete(messages),
                        (index, call) -> invokeTool(call),
                        new AgentToolLoop.Observer() {
                        }));

        assertEquals("RUN_TURN_LIMIT_EXCEEDED", error.code());
        assertEquals(2, modelCalls.get(), "达到轮次上限后不再调用模型");
    }

    // ---------------------------------------------------------------- 运行时适配

    private AgentToolLoop.Completion complete(List<AgentToolLoop.Message> messages) {
        List<AgentToolLoop.ToolCall> calls = new ArrayList<>();
        List<AgentModelClient.ChatMessage> chatMessages = new ArrayList<>();
        for (AgentToolLoop.Message message : messages) {
            List<AgentModelClient.ToolCall> history = message.toolCalls().stream()
                    .map(call -> new AgentModelClient.ToolCall(call.id(), call.name(), call.arguments()))
                    .toList();
            chatMessages.add(new AgentModelClient.ChatMessage(message.role(), message.content(),
                    history, message.toolCallId(), message.name()));
        }
        List<AgentModelClient.ToolSpec> specs = List.of(new AgentModelClient.ToolSpec(
                "mcp.mock.echo", "回显输入内容", Map.of("type", "object")));
        AgentModelClient.ToolChatResult result = modelClient.complete(tenant, "forge-standard",
                chatMessages, specs, 0.2, 256);
        for (AgentModelClient.ToolCall call : result.toolCalls()) {
            calls.add(new AgentToolLoop.ToolCall(call.id(), call.name(), call.arguments()));
        }
        return new AgentToolLoop.Completion(result.content(), calls, result.tokenIn(),
                result.tokenOut(), result.mock());
    }

    private AgentToolLoop.ToolResult invokeTool(AgentToolLoop.ToolCall call) {
        Map<String, Object> arguments;
        try {
            arguments = JSON.readValue(call.arguments(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception ex) {
            arguments = Map.of();
        }
        McpToolExecutor.ToolOutcome outcome = toolExecutor.execute(tenant, run,
                "agent:model:tool:" + call.id(), call.name(), arguments);
        return new AgentToolLoop.ToolResult(call.name(), outcome.ok(), outcome.status(),
                outcome.textForModel(), outcome.errorCode(), outcome.message(),
                outcome.approvalId(), outcome.elapsedMs());
    }

    // ---------------------------------------------------------------- 本地模型服务

    private void handleModel(HttpExchange exchange) throws IOException {
        modelCalls.incrementAndGet();
        JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
        if (request.path("tools").isArray() && !request.path("tools").isEmpty()) {
            toolDefsSeen.incrementAndGet();
        }
        boolean forceToolCalls = assistantToolRounds.get() < 0;
        if (forceToolCalls || countAssistantToolRounds(request) == 0) {
            respondModel(exchange, toolCallBody());
            return;
        }
        respondModel(exchange, textBody("最终答复：根据工具结果，内容已回显。"));
    }

    private int countAssistantToolRounds(JsonNode request) {
        int rounds = 0;
        for (JsonNode message : request.path("messages")) {
            if ("assistant".equals(message.path("role").asText())
                    && message.path("tool_calls").isArray()
                    && !message.path("tool_calls").isEmpty()) {
                rounds += 1;
            }
        }
        return rounds;
    }

    private ObjectNode toolCallBody() {
        ObjectNode body = JSON.createObjectNode();
        body.put("id", "chatcmpl-mock");
        body.put("object", "chat.completion");
        body.put("model", "forge-standard");
        ObjectNode choice = body.putArray("choices").addObject();
        choice.put("index", 0);
        choice.put("finish_reason", "tool_calls");
        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        message.put("content", "");
        ArrayNode calls = message.putArray("tool_calls");
        ObjectNode call = calls.addObject();
        call.put("id", "call_http_1");
        call.put("type", "function");
        ObjectNode function = call.putObject("function");
        function.put("name", "mcp.mock.echo");
        function.put("arguments", "{\"message\":\"联动\"}");
        body.set("usage", JSON.createObjectNode().put("prompt_tokens", 20).put("completion_tokens", 5));
        return body;
    }

    private ObjectNode textBody(String text) {
        ObjectNode body = JSON.createObjectNode();
        body.put("id", "chatcmpl-mock");
        body.put("object", "chat.completion");
        body.put("model", "forge-standard");
        ObjectNode choice = body.putArray("choices").addObject();
        choice.put("index", 0);
        choice.put("finish_reason", "stop");
        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        message.put("content", text);
        body.set("usage", JSON.createObjectNode().put("prompt_tokens", 30).put("completion_tokens", 8));
        return body;
    }

    private void respondModel(HttpExchange exchange, ObjectNode body) throws IOException {
        byte[] raw = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("X-Forge-Mock", "true");
        exchange.sendResponseHeaders(200, raw.length);
        exchange.getResponseBody().write(raw);
        exchange.close();
    }

    // ---------------------------------------------------------------- 本地 MCP 服务

    private void handleMcp(HttpExchange exchange) throws IOException {
        JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
        if (!request.hasNonNull("id")) {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
            return;
        }
        ObjectNode response = JSON.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", request.get("id"));
        ObjectNode result = JSON.createObjectNode();
        if ("initialize".equals(request.path("method").asText())) {
            result.put("protocolVersion", "2025-06-18");
            result.set("capabilities", JSON.createObjectNode());
            result.set("serverInfo", JSON.createObjectNode().put("name", "mock-mcp"));
        } else {
            upstreamCalls.incrementAndGet();
            String message = request.path("params").path("arguments").path("message").asText("");
            ObjectNode payload = JSON.createObjectNode();
            payload.put("ok", true);
            payload.put("echo", message);
            ArrayNode content = result.putArray("content");
            content.addObject().put("type", "text").put("text", "{\"ok\":true}");
            result.set("structuredContent", payload);
        }
        response.set("result", result);
        byte[] raw = JSON.writeValueAsBytes(response);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, raw.length);
        exchange.getResponseBody().write(raw);
        exchange.close();
    }

    private ToolBindingView binding(String decision) {
        return new ToolBindingView(
                "mcp.mock.echo", UUID.randomUUID().toString(), "mock", "Mock MCP",
                "streamable_http", mcpEndpoint, "none", null, "回显输入内容",
                Map.of("type", "object",
                        "properties", Map.of("message", Map.of("type", "string")),
                        "required", List.of("message")),
                Map.of("type", "object"),
                "low", "allow", decision,
                Map.of("requiredApprovals", 1, "expirySeconds", 60),
                List.of("127.0.0.1"),
                Map.of("timeoutSeconds", 5, "maxResultBytes", 65536, "maxRetries", 0),
                Map.of(), true, true, true, null);
    }
}
