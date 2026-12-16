package com.forge.modelgateway.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.modelgateway.config.ModelGatewayProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * OpenAI 兼容 Provider：/chat/completions 与 /embeddings。
 * 可指向 OpenAI、Azure OpenAI、vLLM、Ollama 或企业自建网关。
 *
 * <p>tools / tool_choice 原样透传给上游；流式响应把 delta.tool_calls 拆成增量帧，
 * 非流式响应聚合为完整 tool_calls。
 */
@Component
public class OpenAiCompatibleProvider implements GatewayProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleProvider.class);

    private final ModelGatewayProperties properties;
    private final ObjectMapper objectMapper;
    private final WebClient webClient;

    public OpenAiCompatibleProvider(ModelGatewayProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        ModelGatewayProperties.Openai openai = properties.provider().openai();
        WebClient.Builder builder = WebClient.builder().baseUrl(openai.baseUrl());
        if (openai.configured()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + openai.apiKey());
        }
        this.webClient = builder.build();
    }

    @Override
    public String id() {
        return "openai-compatible";
    }

    @Override
    public boolean mock() {
        return false;
    }

    @Override
    public Flux<ChatChunk> streamChat(ChatCommand command) {
        Map<String, Object> body = requestBody(command, true);
        Duration timeout = Duration.ofSeconds(properties.provider().openai().timeoutSeconds());
        return webClient.post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .retrieve()
                .onStatus(status -> status.isError(), this::toProviderError)
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .mapNotNull(ServerSentEvent::data)
                .takeUntil("[DONE]"::equals)
                .filter(data -> !"[DONE]".equals(data))
                .mapNotNull(this::chunkOf)
                .timeout(timeout)
                .onErrorMap(ex -> ex instanceof ForgeException ? ex
                        : new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR,
                                HttpStatus.BAD_GATEWAY, "模型供应商调用失败", List.of(), ex));
    }

    @Override
    public ChatResult complete(ChatCommand command) {
        Map<String, Object> body = requestBody(command, false);
        Duration timeout = Duration.ofSeconds(properties.provider().openai().timeoutSeconds());
        JsonNode response;
        try {
            response = webClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), this::toProviderError)
                    .bodyToMono(JsonNode.class)
                    .timeout(timeout)
                    .block(timeout);
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型供应商调用失败", List.of(), ex);
        }
        return toResult(response);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        ModelGatewayProperties.Openai openai = properties.provider().openai();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", openai.embeddingModel());
        body.put("input", texts);
        body.put("encoding_format", "float");
        body.put("dimensions", properties.embeddingDimension());
        Duration timeout = Duration.ofSeconds(openai.timeoutSeconds());

        JsonNode response;
        try {
            response = webClient.post()
                    .uri("/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), this::toProviderError)
                    .bodyToMono(JsonNode.class)
                    .timeout(timeout)
                    .block(timeout);
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "向量化模型调用失败", List.of(), ex);
        }
        if (response == null || !response.has("data")) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "向量化模型返回格式不合法");
        }
        List<float[]> vectors = new ArrayList<>();
        for (JsonNode item : response.get("data")) {
            JsonNode embedding = item.get("embedding");
            if (embedding == null || !embedding.isArray()) {
                throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                        "向量化模型未返回 embedding");
            }
            if (embedding.size() != properties.embeddingDimension()) {
                throw new ForgeException(ErrorCodes.EMBEDDING_DIMENSION_MISMATCH, HttpStatus.BAD_GATEWAY,
                        "向量维度与知识库不匹配（期望 " + properties.embeddingDimension()
                                + "，实际 " + embedding.size() + "）");
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < embedding.size(); i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            vectors.add(vector);
        }
        if (vectors.size() != texts.size()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "向量化模型返回条数与输入不一致");
        }
        return vectors;
    }

    // ---------------------------------------------------------------- 请求与响应

    private Map<String, Object> requestBody(ChatCommand command, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", command.model());
        body.put("messages", command.messages().stream().map(this::messageBody).toList());
        body.put("stream", stream);
        if (stream) {
            body.put("stream_options", Map.of("include_usage", true));
        }
        if (command.temperature() != null) {
            body.put("temperature", command.temperature());
        }
        if (command.maxTokens() != null) {
            body.put("max_tokens", command.maxTokens());
        }
        if (command.hasTools()) {
            List<Map<String, Object>> tools = new ArrayList<>();
            for (ToolSpec tool : command.tools()) {
                Map<String, Object> function = new LinkedHashMap<>();
                function.put("name", tool.name());
                function.put("description", tool.description() == null ? "" : tool.description());
                function.put("parameters", tool.parameters() == null ? Map.of() : tool.parameters());
                tools.add(Map.of("type", "function", "function", function));
            }
            body.put("tools", tools);
            body.put("tool_choice", toolChoiceBody(command.toolChoice()));
        }
        return body;
    }

    private Map<String, Object> messageBody(Message message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("role", message.role());
        if (message.content() != null) {
            body.put("content", message.content());
        }
        if (message.toolCalls() != null && !message.toolCalls().isEmpty()) {
            body.put("tool_calls", message.toolCalls().stream().map(call -> Map.of(
                    "id", call.id(),
                    "type", "function",
                    "function", Map.of("name", call.name(), "arguments", call.arguments())))
                    .toList());
        }
        if (message.toolCallId() != null) {
            body.put("tool_call_id", message.toolCallId());
        }
        if (message.name() != null) {
            body.put("name", message.name());
        }
        return body;
    }

    private Object toolChoiceBody(String toolChoice) {
        if (toolChoice == null || toolChoice.isBlank()) {
            return "auto";
        }
        if ("auto".equals(toolChoice) || "none".equals(toolChoice) || "required".equals(toolChoice)) {
            return toolChoice;
        }
        return Map.of("type", "function", "function", Map.of("name", toolChoice));
    }

    private ChatChunk chunkOf(String data) {
        try {
            JsonNode node = objectMapper.readTree(data);
            JsonNode choices = node.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                return null;
            }
            JsonNode choice = choices.get(0);
            JsonNode delta = choice.path("delta");
            String content = delta.hasNonNull("content") ? delta.get("content").asText() : "";
            List<ToolCallDelta> toolCalls = new ArrayList<>();
            JsonNode deltas = delta.get("tool_calls");
            if (deltas != null && deltas.isArray()) {
                for (JsonNode item : deltas) {
                    JsonNode function = item.path("function");
                    toolCalls.add(new ToolCallDelta(
                            item.path("index").asInt(0),
                            item.hasNonNull("id") ? item.get("id").asText() : null,
                            function.hasNonNull("name") ? function.get("name").asText() : null,
                            function.hasNonNull("arguments") ? function.get("arguments").asText() : null));
                }
            }
            String finishReason = choice.hasNonNull("finish_reason")
                    ? choice.get("finish_reason").asText() : null;
            if (content.isEmpty() && toolCalls.isEmpty() && finishReason == null) {
                return null;
            }
            return new ChatChunk(content, toolCalls, finishReason);
        } catch (Exception ex) {
            log.debug("忽略无法解析的模型流式片段");
            return null;
        }
    }

    private ChatResult toResult(JsonNode body) {
        if (body == null || !body.has("choices") || body.get("choices").isEmpty()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型供应商响应缺少 choices");
        }
        JsonNode choice = body.get("choices").get(0);
        JsonNode message = choice.path("message");
        String content = message.hasNonNull("content") ? message.get("content").asText() : "";
        List<ToolCall> toolCalls = new ArrayList<>();
        JsonNode calls = message.get("tool_calls");
        if (calls != null && calls.isArray()) {
            for (JsonNode item : calls) {
                JsonNode function = item.path("function");
                String name = function.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                toolCalls.add(new ToolCall(
                        item.path("id").asText("call_" + toolCalls.size()),
                        name,
                        function.hasNonNull("arguments") ? function.get("arguments").asText() : "{}"));
            }
        }
        String finishReason = choice.hasNonNull("finish_reason")
                ? choice.get("finish_reason").asText()
                : (toolCalls.isEmpty() ? "stop" : "tool_calls");
        JsonNode usage = body.path("usage");
        long tokenIn = usage.path("prompt_tokens").asLong(Math.max(1, content.length() / 4));
        long tokenOut = usage.path("completion_tokens").asLong(Math.max(1, content.length() / 4));
        return new ChatResult(content, toolCalls, finishReason, tokenIn, tokenOut);
    }

    private Mono<? extends Throwable> toProviderError(org.springframework.web.reactive.function.client.ClientResponse response) {
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> {
                    log.warn("模型供应商返回错误 status={} body={}", response.statusCode().value(),
                            body.length() > 500 ? body.substring(0, 500) : body);
                    HttpStatus status = response.statusCode().value() == 429
                            ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_GATEWAY;
                    return new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, status,
                            "模型供应商调用失败（HTTP " + response.statusCode().value() + "）");
                });
    }
}
