package com.forge.modelgateway.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.modelgateway.config.ModelGatewayProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/** Mock Provider 的 OpenAI 兼容 tool_calls 行为：按计划调用、计划耗尽后给出最终答复。 */
class MockGatewayProviderToolTest {

    private static final List<GatewayProvider.ToolSpec> TOOLS = List.of(
            new GatewayProvider.ToolSpec("mcp.mock.echo", "回显输入内容",
                    Map.of("type", "object", "properties", Map.of("message", Map.of("type", "string")))),
            new GatewayProvider.ToolSpec("mcp.mock.create_ticket", "创建工单",
                    Map.of("type", "object")));

    private MockGatewayProvider provider(List<MockModelProperties.ToolStep> plan) {
        MockModelProperties mock = new MockModelProperties(true, 0, 0, "固定回复",
                List.of("forge-standard", "forge-embedding"), plan);
        ModelGatewayProperties gateway = new ModelGatewayProperties(
                new ModelGatewayProperties.Provider(
                        new ModelGatewayProperties.Openai("", "https://api.openai.com/v1",
                                "gpt-4.1-mini", "text-embedding-3-small", 60)),
                1024, false, List.of("forge-standard"), "forge-embedding");
        return new MockGatewayProvider(mock, gateway, new ObjectMapper());
    }

    private GatewayProvider.ChatCommand command(List<GatewayProvider.Message> messages,
                                                List<GatewayProvider.ToolSpec> tools,
                                                String toolChoice) {
        return new GatewayProvider.ChatCommand("forge-standard", "forge-standard", messages,
                0.2, 512, tools, toolChoice);
    }

    @Test
    void returnsPlannedToolCallWhenToolsProvided() {
        MockGatewayProvider provider = provider(List.of(
                new MockModelProperties.ToolStep("echo", Map.of("message", "你好"))));

        GatewayProvider.ChatResult result = provider.complete(command(
                List.of(new GatewayProvider.Message("user", "查一下客户")), TOOLS, "auto"));

        assertTrue(result.hasToolCalls());
        assertEquals("tool_calls", result.finishReason());
        GatewayProvider.ToolCall call = result.toolCalls().get(0);
        // 计划里写末段名，实际返回全名，保证运行时能按绑定执行。
        assertEquals("mcp.mock.echo", call.name());
        assertTrue(call.arguments().contains("你好"));
        assertTrue(call.id().startsWith("call_mock_"));
    }

    @Test
    void returnsFinalAnswerAfterToolResult() {
        MockGatewayProvider provider = provider(List.of(
                new MockModelProperties.ToolStep("echo", Map.of("message", "你好"))));

        List<GatewayProvider.Message> messages = new ArrayList<>();
        messages.add(new GatewayProvider.Message("user", "查一下客户"));
        messages.add(new GatewayProvider.Message("assistant", "",
                List.of(new GatewayProvider.ToolCall("call_mock_1", "mcp.mock.echo",
                        "{\"message\":\"你好\"}")), null, null));
        messages.add(new GatewayProvider.Message("tool", "【工具结果】echo: 你好", List.of(),
                "call_mock_1", "mcp.mock.echo"));

        GatewayProvider.ChatResult result = provider.complete(command(messages, TOOLS, "auto"));

        assertFalse(result.hasToolCalls());
        assertTrue(result.content().contains("已收到 1 条工具结果"));
        assertEquals("stop", result.finishReason());
    }

    @Test
    void respectsToolChoiceNone() {
        MockGatewayProvider provider = provider(List.of(
                new MockModelProperties.ToolStep("echo", Map.of("message", "你好"))));

        GatewayProvider.ChatResult result = provider.complete(command(
                List.of(new GatewayProvider.Message("user", "查一下客户")), TOOLS, "none"));

        assertFalse(result.hasToolCalls());
    }

    @Test
    void ignoresPlanWhenToolNotOffered() {
        MockGatewayProvider provider = provider(List.of(
                new MockModelProperties.ToolStep("delete_customer", Map.of())));

        GatewayProvider.ChatResult result = provider.complete(command(
                List.of(new GatewayProvider.Message("user", "删除客户")), TOOLS, "auto"));

        assertFalse(result.hasToolCalls());
    }

    @Test
    void streamsToolCallDeltaWhenToolPlanned() {
        MockGatewayProvider provider = provider(List.of(
                new MockModelProperties.ToolStep("echo", Map.of("message", "流式"))));

        Flux<GatewayProvider.ChatChunk> stream = provider.streamChat(command(
                List.of(new GatewayProvider.Message("user", "流式调用")), TOOLS, "auto"));
        List<GatewayProvider.ChatChunk> chunks = stream.collectList().block();

        assertTrue(chunks != null && !chunks.isEmpty());
        GatewayProvider.ChatChunk last = chunks.get(chunks.size() - 1);
        assertEquals("tool_calls", last.finishReason());
        assertEquals(1, last.toolCalls().size());
        assertEquals("mcp.mock.echo", last.toolCalls().get(0).name());
        assertTrue(last.toolCalls().get(0).arguments().contains("流式"));
    }

    @Test
    void plainTextStreamEndsWithStopChunk() {
        MockGatewayProvider provider = provider(List.of());
        List<GatewayProvider.ChatChunk> chunks = provider.streamChat(command(
                        List.of(new GatewayProvider.Message("user", "你好")), List.of(), null))
                .collectList().block();

        assertTrue(chunks != null && chunks.size() > 1);
        assertEquals("stop", chunks.get(chunks.size() - 1).finishReason());
        assertFalse(chunks.get(0).content().isEmpty());
    }
}
