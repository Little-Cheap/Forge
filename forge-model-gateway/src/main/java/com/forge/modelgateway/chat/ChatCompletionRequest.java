package com.forge.modelgateway.chat;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/** OpenAI 兼容请求的最小字段集。未知字段忽略，保证向前兼容。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatCompletionRequest(
        String model,
        List<ChatMessage> messages,
        Boolean stream,
        @JsonProperty("max_tokens") Integer maxTokens,
        Double temperature,
        @JsonProperty("stream_options") Map<String, Object> streamOptions,
        List<ToolDefinition> tools,
        @JsonProperty("tool_choice") Object toolChoice,
        @JsonProperty("parallel_tool_calls") Boolean parallelToolCalls) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChatMessage(
            String role,
            String content,
            @JsonProperty("tool_calls") List<ToolCall> toolCalls,
            @JsonProperty("tool_call_id") String toolCallId,
            String name) {
    }

    /** 工具定义：type 固定 function，function.parameters 为 JSON Schema。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToolDefinition(String type, ToolFunction function) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToolFunction(String name, String description, Map<String, Object> parameters) {
    }

    /** 模型返回的工具调用；function.arguments 是 JSON 字符串。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToolCall(String id, String type, ToolCallFunction function) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToolCallFunction(String name, String arguments) {
    }

    /**
     * 归一化 tool_choice：字符串直接使用；对象形式取 function.name 作为强制工具名。
     * 缺省为 auto，与 OpenAI 行为一致。
     */
    @SuppressWarnings("unchecked")
    public String toolChoiceMode() {
        if (toolChoice == null) {
            return "auto";
        }
        if (toolChoice instanceof String value) {
            return value.isBlank() ? "auto" : value;
        }
        if (toolChoice instanceof Map<?, ?> map) {
            Object function = map.get("function");
            if (function instanceof Map<?, ?> fn && fn.get("name") != null) {
                return String.valueOf(fn.get("name"));
            }
            Object type = map.get("type");
            return type == null ? "auto" : String.valueOf(type);
        }
        return "auto";
    }
}
