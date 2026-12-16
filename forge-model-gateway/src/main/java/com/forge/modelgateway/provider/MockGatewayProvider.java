package com.forge.modelgateway.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.modelgateway.config.ModelGatewayProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/**
 * 本地 Mock Provider：无密钥时的默认实现。
 *
 * <p>回复会优先摘录提示词中的检索片段，便于验证「检索 → 引用 → 答案」链路；
 * 所有内容都带有 Mock 标识，不伪装成真实模型结论。
 *
 * <p>配置 forge.mock.tool-plan 且请求携带 tools 时，按对话中已有的 assistant tool_calls 轮数
 * 依次返回计划中的工具调用，用于离线验证运行时自主循环；计划耗尽后返回最终答复。
 */
@Component
public class MockGatewayProvider implements GatewayProvider {

    private static final int CHUNK_SIZE = 12;

    private final MockModelProperties mockProperties;
    private final ModelGatewayProperties gatewayProperties;
    private final ObjectMapper json;

    public MockGatewayProvider(MockModelProperties mockProperties, ModelGatewayProperties gatewayProperties,
                               ObjectMapper json) {
        this.mockProperties = mockProperties;
        this.gatewayProperties = gatewayProperties;
        this.json = json;
    }

    @Override
    public String id() {
        return "mock";
    }

    @Override
    public boolean mock() {
        return true;
    }

    @Override
    public Flux<ChatChunk> streamChat(ChatCommand command) {
        if (!mockProperties.isEnabled()) {
            return Flux.error(new ForgeException("MOCK_DISABLED", HttpStatus.SERVICE_UNAVAILABLE,
                    "Mock 模型已关闭，请配置真实模型密钥"));
        }
        if (mockProperties.getErrorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < mockProperties.getErrorRate()) {
            return Flux.error(new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR,
                    HttpStatus.SERVICE_UNAVAILABLE, "模拟模型供应商不可用"));
        }
        List<ToolCall> calls = plannedCalls(command);
        if (!calls.isEmpty()) {
            List<ToolCallDelta> deltas = new ArrayList<>();
            for (int index = 0; index < calls.size(); index += 1) {
                ToolCall call = calls.get(index);
                deltas.add(new ToolCallDelta(index, call.id(), call.name(), call.arguments()));
            }
            return Flux.just(new ChatChunk("", deltas, "tool_calls"));
        }
        List<String> chunks = split(reply(command));
        Flux<ChatChunk> content = Flux.fromIterable(chunks).map(ChatChunk::text);
        if (mockProperties.getDelayMs() > 0) {
            content = content.delayElements(Duration.ofMillis(mockProperties.getDelayMs()));
        }
        return content.concatWith(Flux.just(ChatChunk.finished("stop")));
    }

    @Override
    public ChatResult complete(ChatCommand command) {
        if (!mockProperties.isEnabled()) {
            throw new ForgeException("MOCK_DISABLED", HttpStatus.SERVICE_UNAVAILABLE,
                    "Mock 模型已关闭，请配置真实模型密钥");
        }
        if (mockProperties.getErrorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < mockProperties.getErrorRate()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR,
                    HttpStatus.SERVICE_UNAVAILABLE, "模拟模型供应商不可用");
        }
        long tokenIn = estimateTokens(command.messages());
        List<ToolCall> calls = plannedCalls(command);
        if (!calls.isEmpty()) {
            return new ChatResult("", calls, "tool_calls", tokenIn,
                    Math.max(1, calls.size() * 8L));
        }
        String reply = reply(command);
        return new ChatResult(reply, List.of(), "stop", tokenIn, Math.max(1, reply.length() / 4));
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return MockEmbeddings.embed(texts, gatewayProperties.embeddingDimension());
    }

    // ---------------------------------------------------------------- 工具计划

    private List<ToolCall> plannedCalls(ChatCommand command) {
        if (!command.hasTools() || command.toolsDisabled()) {
            return List.of();
        }
        List<MockModelProperties.ToolStep> plan = mockProperties.getToolPlan();
        if (plan == null || plan.isEmpty()) {
            return List.of();
        }
        int rounds = completedToolRounds(command.messages());
        if (rounds >= plan.size()) {
            return List.of();
        }
        MockModelProperties.ToolStep step = plan.get(rounds);
        ToolSpec spec = matchTool(command.tools(), step.tool());
        if (spec == null) {
            // 计划中的工具不在本次请求的可用工具内：不伪造调用，直接走文本回复。
            return List.of();
        }
        return List.of(new ToolCall("call_mock_" + (rounds + 1), spec.name(), write(step.arguments())));
    }

    private int completedToolRounds(List<Message> messages) {
        if (messages == null) {
            return 0;
        }
        int rounds = 0;
        for (Message message : messages) {
            if (message != null && "assistant".equals(message.role())
                    && message.toolCalls() != null && !message.toolCalls().isEmpty()) {
                rounds += 1;
            }
        }
        return rounds;
    }

    private ToolSpec matchTool(List<ToolSpec> tools, String planned) {
        if (planned == null || planned.isBlank()) {
            return null;
        }
        for (ToolSpec tool : tools) {
            if (planned.equals(tool.name())) {
                return tool;
            }
        }
        for (ToolSpec tool : tools) {
            String name = tool.name();
            if (name != null && name.endsWith("." + planned)) {
                return tool;
            }
        }
        return null;
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    // ---------------------------------------------------------------- 文本回复

    private String reply(ChatCommand command) {
        int toolMessages = countRole(command.messages(), "tool");
        if (toolMessages > 0) {
            return "（Mock Provider）已收到 " + toolMessages + " 条工具结果，"
                    + "基于工具返回整理结论如下：" + toolResultExcerpt(command.messages())
                    + "\n以上为本地 Mock 回复，仅用于验证工具调用循环；配置模型密钥后可获得真实生成答案。";
        }
        String excerpt = contextExcerpt(command.messages());
        if (excerpt != null) {
            return "（Mock Provider）根据检索到的知识片段，参考要点如下：\n\n"
                    + excerpt
                    + "\n\n以上为本地 Mock 回复，仅用于验证链路；配置模型密钥后可获得真实生成答案。";
        }
        return "（Mock Provider）" + mockProperties.getReply()
                + "\n当前未配置模型密钥，答案不基于真实推理，仅用于本地联调。";
    }

    private int countRole(List<Message> messages, String role) {
        if (messages == null) {
            return 0;
        }
        int count = 0;
        for (Message message : messages) {
            if (message != null && role.equals(message.role())) {
                count += 1;
            }
        }
        return count;
    }

    private String toolResultExcerpt(List<Message> messages) {
        for (int index = messages.size() - 1; index >= 0; index -= 1) {
            Message message = messages.get(index);
            if (message == null || !"tool".equals(message.role()) || message.content() == null) {
                continue;
            }
            String compact = message.content().replaceAll("\\s+", " ").strip();
            return compact.length() <= 160 ? compact : compact.substring(0, 160) + "…";
        }
        return "工具未返回可读内容";
    }

    private String contextExcerpt(List<Message> messages) {
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message message = messages.get(i);
            if (message == null || !"user".equals(message.role()) || message.content() == null) {
                continue;
            }
            int marker = message.content().indexOf("【知识片段】");
            if (marker < 0) {
                continue;
            }
            String context = message.content().substring(marker + "【知识片段】".length()).trim();
            int end = context.indexOf("\n\n");
            if (end > 0) {
                context = context.substring(0, end);
            }
            String compact = context.replaceAll("\\s+", " ").trim();
            if (compact.isEmpty()) {
                return null;
            }
            return compact.length() <= 220 ? compact : compact.substring(0, 220) + "…";
        }
        return null;
    }

    private long estimateTokens(List<Message> messages) {
        long chars = 0;
        if (messages != null) {
            for (Message message : messages) {
                if (message != null && message.content() != null) {
                    chars += message.content().length();
                }
            }
        }
        return Math.max(1, chars / 4);
    }

    private List<String> split(String content) {
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < content.length(); i += CHUNK_SIZE) {
            chunks.add(content.substring(i, Math.min(content.length(), i + CHUNK_SIZE)));
        }
        return chunks.isEmpty() ? List.of("") : chunks;
    }
}
