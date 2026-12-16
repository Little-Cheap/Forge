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
    public Flux<String> streamChat(ChatCommand command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", command.model());
        body.put("messages", command.messages().stream()
                .map(message -> Map.of("role", message.role(), "content", message.content()))
                .toList());
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        if (command.temperature() != null) {
            body.put("temperature", command.temperature());
        }
        if (command.maxTokens() != null) {
            body.put("max_tokens", command.maxTokens());
        }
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
                .mapNotNull(this::deltaOf)
                .timeout(timeout)
                .onErrorMap(ex -> ex instanceof ForgeException ? ex
                        : new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR,
                                HttpStatus.BAD_GATEWAY, "模型供应商调用失败", List.of(), ex));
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

    private String deltaOf(String data) {
        try {
            JsonNode node = objectMapper.readTree(data);
            JsonNode choices = node.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                return null;
            }
            JsonNode delta = choices.get(0).get("delta");
            if (delta == null) {
                return null;
            }
            JsonNode content = delta.get("content");
            return content == null || content.isNull() ? null : content.asText();
        } catch (Exception ex) {
            log.debug("忽略无法解析的模型流式片段");
            return null;
        }
    }
}
