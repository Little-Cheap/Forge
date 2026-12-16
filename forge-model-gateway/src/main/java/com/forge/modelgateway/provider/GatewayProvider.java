package com.forge.modelgateway.provider;

import java.util.List;
import java.util.Map;
import reactor.core.publisher.Flux;

/**
 * 网关内部供应商抽象：只描述「一次对话/一次向量化」，
 * 与对外 OpenAI 兼容协议解耦，便于后续接入 DashScope / vLLM。
 *
 * <p>P6 起对话支持 OpenAI 兼容的 tools / tool_choice / tool_calls：
 * 非流式由 {@link #complete(ChatCommand)} 返回完整结果，流式由 {@link #streamChat(ChatCommand)}
 * 返回内容与工具调用增量。供应商只负责协议转换，不决定工具能否执行。
 */
public interface GatewayProvider {

    String id();

    boolean mock();

    Flux<ChatChunk> streamChat(ChatCommand command);

    ChatResult complete(ChatCommand command);

    List<float[]> embed(List<String> texts);

    /** 暴露给模型的工具定义，parameters 为 JSON Schema。 */
    record ToolSpec(String name, String description, Map<String, Object> parameters) {
    }

    /** 完整工具调用（非流式聚合结果）。arguments 保持模型返回的原始 JSON 字符串。 */
    record ToolCall(String id, String name, String arguments) {
    }

    /** 流式工具调用增量；index 用于把同一调用拆成多帧拼接。 */
    record ToolCallDelta(int index, String id, String name, String arguments) {
    }

    record Message(String role, String content, List<ToolCall> toolCalls, String toolCallId,
                   String name) {

        public Message(String role, String content) {
            this(role, content, List.of(), null, null);
        }
    }

    /**
     * 一次对话请求。toolChoice 取值：auto / none / required，或指定工具名（强制调用）。
     */
    record ChatCommand(
            String alias,
            String model,
            List<Message> messages,
            Double temperature,
            Integer maxTokens,
            List<ToolSpec> tools,
            String toolChoice) {

        public ChatCommand(String alias, String model, List<Message> messages,
                           Double temperature, Integer maxTokens) {
            this(alias, model, messages, temperature, maxTokens, List.of(), null);
        }

        public boolean hasTools() {
            return tools != null && !tools.isEmpty();
        }

        public boolean toolsDisabled() {
            return "none".equals(toolChoice);
        }
    }

    /** 流式增量：内容、工具调用增量、结束原因三者按帧出现。 */
    record ChatChunk(String content, List<ToolCallDelta> toolCalls, String finishReason) {

        public static ChatChunk text(String content) {
            return new ChatChunk(content, List.of(), null);
        }

        public static ChatChunk finished(String finishReason) {
            return new ChatChunk("", List.of(), finishReason);
        }
    }

    /** 非流式完整结果。 */
    record ChatResult(String content, List<ToolCall> toolCalls, String finishReason,
                      long tokenIn, long tokenOut) {

        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }
}
