package com.forge.modelgateway.chat;

import com.forge.modelgateway.provider.GatewayProvider;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 非流式 OpenAI 兼容响应组装：单独抽出便于对 tool_calls 响应结构做单测。 */
final class ChatCompletionResponses {

    private ChatCompletionResponses() {
    }

    static Map<String, Object> completion(String alias, String provider, boolean mock,
                                          GatewayProvider.ChatResult result,
                                          long fallbackPromptTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl_" + Instant.now().toEpochMilli());
        body.put("object", "chat.completion");
        body.put("created", Instant.now().getEpochSecond());
        body.put("model", alias);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", result.content() == null ? "" : result.content());
        if (result.hasToolCalls()) {
            message.put("tool_calls", result.toolCalls().stream().map(call -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", call.id());
                item.put("type", "function");
                item.put("function", Map.of("name", call.name(), "arguments", call.arguments()));
                return item;
            }).toList());
        }
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", result.finishReason() == null
                ? (result.hasToolCalls() ? "tool_calls" : "stop") : result.finishReason());
        body.put("choices", List.of(choice));
        long inputTokens = result.tokenIn() > 0 ? result.tokenIn() : fallbackPromptTokens;
        long outputTokens = result.tokenOut() > 0 ? result.tokenOut()
                : Math.max(1, (result.content() == null ? 0 : result.content().length()) / 4);
        body.put("usage", Map.of(
                "prompt_tokens", inputTokens,
                "completion_tokens", outputTokens,
                "total_tokens", inputTokens + outputTokens));
        body.put("x_forge", Map.of(
                "alias", alias,
                "provider", provider,
                "mock", mock,
                "estimatedUsage", true));
        return body;
    }
}
