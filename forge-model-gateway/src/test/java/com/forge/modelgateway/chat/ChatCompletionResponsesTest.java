package com.forge.modelgateway.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.modelgateway.provider.GatewayProvider;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** OpenAI 兼容响应结构：tool_calls 与 finish_reason 必须符合客户端预期。 */
class ChatCompletionResponsesTest {

    @Test
    @SuppressWarnings("unchecked")
    void rendersToolCallsInOpenAiShape() {
        GatewayProvider.ChatResult result = new GatewayProvider.ChatResult("", List.of(
                new GatewayProvider.ToolCall("call_1", "mcp.crm.echo", "{\"message\":\"hi\"}")),
                "tool_calls", 12, 4);

        Map<String, Object> body = ChatCompletionResponses.completion("forge-standard", "mock",
                true, result, 10);
        Map<String, Object> choice = ((List<Map<String, Object>>) body.get("choices")).get(0);
        Map<String, Object> message = (Map<String, Object>) choice.get("message");

        assertEquals("tool_calls", choice.get("finish_reason"));
        assertEquals("assistant", message.get("role"));
        assertEquals("", message.get("content"));
        List<Map<String, Object>> calls = (List<Map<String, Object>>) message.get("tool_calls");
        assertEquals(1, calls.size());
        assertEquals("call_1", calls.get(0).get("id"));
        Map<String, Object> function = (Map<String, Object>) calls.get(0).get("function");
        assertEquals("mcp.crm.echo", function.get("name"));
        assertTrue(String.valueOf(function.get("arguments")).contains("hi"));
        assertEquals(true, ((Map<String, Object>) body.get("x_forge")).get("mock"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsPlainAnswerWithStopReason() {
        GatewayProvider.ChatResult result = new GatewayProvider.ChatResult("最终答复",
                List.of(), "stop", 8, 3);

        Map<String, Object> body = ChatCompletionResponses.completion("forge-standard",
                "openai-compatible", false, result, 8);
        Map<String, Object> choice = ((List<Map<String, Object>>) body.get("choices")).get(0);
        Map<String, Object> message = (Map<String, Object>) choice.get("message");

        assertEquals("stop", choice.get("finish_reason"));
        assertEquals("最终答复", message.get("content"));
        assertEquals(false, message.containsKey("tool_calls"));
    }
}
