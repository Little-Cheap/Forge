package com.forge.runtime.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 通过模型网关做非流式补全。运行时只见别名，不见供应商密钥；
 * 网关返回 X-Forge-Mock 时原样记录，运行记录会标注 mock。
 *
 * <p>支持 OpenAI 兼容的 tools / tool_calls：运行时把可用工具定义交给模型，
 * 模型返回 tool_calls 后由上层执行并把结果作为 tool 消息回传，直到不再请求工具。
 */
@Component
public class AgentModelClient {

    private static final Logger log = LoggerFactory.getLogger(AgentModelClient.class);

    private final WebClient webClient;
    private final RunProperties properties;

    public AgentModelClient(ForgeProperties forgeProperties, RunProperties properties) {
        this.properties = properties;
        this.webClient = WebClient.builder().baseUrl(forgeProperties.gateway().baseUrl()).build();
    }

    /** 纯文本补全（保留原有语义）。 */
    public ModelResult complete(TenantContext tenant, String alias, String systemPrompt,
                                String userPrompt, double temperature, int maxOutputTokens) {
        ToolChatResult result = complete(tenant, alias, List.of(
                        ChatMessage.system(systemPrompt == null ? "" : systemPrompt),
                        ChatMessage.user(userPrompt)),
                List.of(), temperature, maxOutputTokens);
        return new ModelResult(result.content(), result.tokenIn(), result.tokenOut(), result.mock());
    }

    /** 工具感知补全：请求携带 tools，响应可能包含 tool_calls。 */
    public ToolChatResult complete(TenantContext tenant, String alias, List<ChatMessage> messages,
                                   List<ToolSpec> tools, Double temperature, int maxOutputTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", alias);
        body.put("messages", messages.stream().map(this::messageBody).toList());
        body.put("stream", false);
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        body.put("max_tokens", maxOutputTokens);
        if (tools != null && !tools.isEmpty()) {
            List<Map<String, Object>> toolBodies = new ArrayList<>();
            for (ToolSpec tool : tools) {
                Map<String, Object> function = new LinkedHashMap<>();
                function.put("name", tool.name());
                function.put("description", tool.description() == null ? "" : tool.description());
                function.put("parameters", tool.parameters() == null ? Map.of() : tool.parameters());
                toolBodies.add(Map.of("type", "function", "function", function));
            }
            body.put("tools", toolBodies);
            body.put("tool_choice", "auto");
        }
        Duration timeout = Duration.ofMillis(properties.modelTimeoutMs());
        try {
            ResponseEntity<JsonNode> entity = webClient.post()
                    .uri("/v1/chat/completions")
                    .headers(headers -> tenantHeaders(headers, tenant))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), response -> response.bodyToMono(String.class)
                            .defaultIfEmpty("")
                            .map(errorBody -> {
                                log.warn("模型网关错误 status={} body={}", response.statusCode().value(),
                                        errorBody.length() > 300 ? errorBody.substring(0, 300) : errorBody);
                                return new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE,
                                        HttpStatus.BAD_GATEWAY,
                                        "模型网关调用失败（HTTP " + response.statusCode().value() + "）");
                            }))
                    .toEntity(JsonNode.class)
                    .block(timeout);
            if (entity == null || entity.getBody() == null) {
                throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                        "模型网关返回为空");
            }
            return parse(entity);
        } catch (ForgeException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("模型调用失败 alias={}：{}", alias, ex.getMessage());
            throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                    "模型网关不可用，请确认 forge-model-gateway 已启动", List.of(), ex);
        }
    }

    private Map<String, Object> messageBody(ChatMessage message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("role", message.role());
        if (message.content() != null) {
            body.put("content", message.content());
        }
        if (message.toolCalls() != null && !message.toolCalls().isEmpty()) {
            List<Map<String, Object>> calls = new ArrayList<>();
            for (ToolCall call : message.toolCalls()) {
                calls.add(Map.of(
                        "id", call.id(),
                        "type", "function",
                        "function", Map.of("name", call.name(), "arguments", call.arguments())));
            }
            body.put("tool_calls", calls);
        }
        if (message.toolCallId() != null) {
            body.put("tool_call_id", message.toolCallId());
        }
        if (message.name() != null) {
            body.put("name", message.name());
        }
        return body;
    }

    private ToolChatResult parse(ResponseEntity<JsonNode> entity) {
        JsonNode body = entity.getBody();
        JsonNode choices = body.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型响应缺少 choices");
        }
        JsonNode message = choices.get(0).path("message");
        String text = message.path("content").asText("");
        List<ToolCall> toolCalls = new ArrayList<>();
        JsonNode calls = message.get("tool_calls");
        if (calls != null && calls.isArray()) {
            int index = 0;
            for (JsonNode item : calls) {
                JsonNode function = item.path("function");
                String name = function.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                String id = item.path("id").asText("");
                if (id.isBlank()) {
                    id = "call_" + index;
                }
                String arguments = function.hasNonNull("arguments")
                        ? function.get("arguments").asText() : "{}";
                toolCalls.add(new ToolCall(id, name, arguments));
                index += 1;
            }
        }
        if (text.isBlank() && toolCalls.isEmpty()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型返回空内容");
        }
        JsonNode usage = body.path("usage");
        long tokenIn = usage.path("prompt_tokens").asLong(estimateTokens(text));
        long tokenOut = usage.path("completion_tokens").asLong(Math.max(1, text.length() / 4));
        String mockHeader = entity.getHeaders().getFirst("X-Forge-Mock");
        boolean mock = mockHeader != null ? Boolean.parseBoolean(mockHeader)
                : body.path("x_forge").path("mock").asBoolean(false);
        parseWarn(body);
        return new ToolChatResult(text, toolCalls, tokenIn, tokenOut, mock);
    }

    private void parseWarn(JsonNode body) {
        JsonNode warn = body.path("x_forge").get("warning");
        if (warn != null && !warn.isNull()) {
            log.warn("模型网关提示：{}", warn.asText());
        }
    }

    private long estimateTokens(String text) {
        return Math.max(1, text.length() / 4);
    }

    private void tenantHeaders(org.springframework.http.HttpHeaders headers, TenantContext tenant) {
        headers.set("X-Forge-Tenant", tenant.tenantId().toString());
        if (tenant.userId() != null) {
            headers.set("X-Forge-User", tenant.userId().toString());
        }
        if (!tenant.roles().isEmpty()) {
            headers.set("X-Forge-Roles", String.join(",", tenant.roles()));
        }
    }

    public record ModelResult(String text, long tokenIn, long tokenOut, boolean mock) {
    }

    /** 发给模型的消息：assistant 可携带 tool_calls，tool 通过 toolCallId 关联调用。 */
    public record ChatMessage(String role, String content, List<ToolCall> toolCalls,
                              String toolCallId, String name) {

        public static ChatMessage system(String content) {
            return new ChatMessage("system", content, List.of(), null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", content, List.of(), null, null);
        }

        public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
            return new ChatMessage("assistant", content, toolCalls, null, null);
        }

        public static ChatMessage tool(String toolCallId, String name, String content) {
            return new ChatMessage("tool", content, List.of(), toolCallId, name);
        }
    }

    public record ToolSpec(String name, String description, Map<String, Object> parameters) {
    }

    public record ToolCall(String id, String name, String arguments) {
    }

    public record ToolChatResult(String content, List<ToolCall> toolCalls, long tokenIn, long tokenOut,
                                 boolean mock) {

        public boolean hasToolCalls() {
            return toolCalls != null && !toolCalls.isEmpty();
        }
    }
}
