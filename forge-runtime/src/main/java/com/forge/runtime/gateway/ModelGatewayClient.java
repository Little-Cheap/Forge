package com.forge.runtime.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.config.AskProperties;
import com.forge.runtime.config.KnowledgeProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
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
 * 模型网关客户端：运行时只通过网关调用模型，不持有供应商密钥、不感知供应商模型名。
 * 向量化是阻塞调用（运行在 boundedElastic），对话是流式调用。
 */
@Component
public class ModelGatewayClient {

    private static final Logger log = LoggerFactory.getLogger(ModelGatewayClient.class);
    private static final String EMBEDDING_ALIAS = "forge-embedding";

    private final WebClient webClient;
    private final AskProperties askProperties;
    private final KnowledgeProperties knowledgeProperties;
    private final ObjectMapper objectMapper;
    private final AtomicReference<CachedStatus> statusCache = new AtomicReference<>();

    public ModelGatewayClient(ForgeProperties forgeProperties, AskProperties askProperties,
                              KnowledgeProperties knowledgeProperties, ObjectMapper objectMapper) {
        this.webClient = WebClient.builder().baseUrl(forgeProperties.gateway().baseUrl()).build();
        this.askProperties = askProperties;
        this.knowledgeProperties = knowledgeProperties;
        this.objectMapper = objectMapper;
    }

    public GatewayStatus status(TenantContext tenant) {
        CachedStatus cached = statusCache.get();
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt() > now) {
            return cached.status();
        }
        try {
            JsonNode body = webClient.get()
                    .uri("/v1/gateway/status")
                    .headers(headers -> tenantHeaders(headers, tenant))
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .timeout(Duration.ofSeconds(3))
                    .block(Duration.ofSeconds(3));
            GatewayStatus status = new GatewayStatus(
                    body == null ? "unknown" : body.path("provider").asText("unknown"),
                    body != null && body.path("mock").asBoolean(true),
                    body == null ? "模型网关状态未知" : body.path("note").asText(""));
            statusCache.set(new CachedStatus(status, now + 30_000));
            return status;
        } catch (Exception ex) {
            log.warn("读取模型网关状态失败：{}", ex.getMessage());
            return new GatewayStatus("unavailable", true, "模型网关不可用，请检查 forge-model-gateway 是否启动");
        }
    }

    public List<float[]> embed(TenantContext tenant, List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", EMBEDDING_ALIAS);
        body.put("input", texts);
        body.put("dimensions", knowledgeProperties.embeddingDimension());
        Duration timeout = Duration.ofSeconds(30);
        try {
            JsonNode response = webClient.post()
                    .uri("/v1/embeddings")
                    .headers(headers -> tenantHeaders(headers, tenant))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .onStatus(status -> status.isError(), this::toGatewayError)
                    .bodyToMono(JsonNode.class)
                    .timeout(timeout)
                    .block(timeout);
            return parseEmbeddings(response, texts.size());
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                    "向量化服务不可用，请确认模型网关已启动", List.of(), ex);
        }
    }

    public Flux<String> streamChat(TenantContext tenant, List<ChatMessage> messages,
                                   Double temperature, Integer maxTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", askProperties.modelAlias());
        body.put("messages", messages.stream()
                .map(message -> Map.of("role", message.role(), "content", message.content()))
                .toList());
        body.put("stream", true);
        body.put("temperature", temperature == null ? 0.2 : temperature);
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        return webClient.post()
                .uri("/v1/chat/completions")
                .headers(headers -> tenantHeaders(headers, tenant))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .retrieve()
                .onStatus(status -> status.isError(), this::toGatewayError)
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {
                })
                .mapNotNull(ServerSentEvent::data)
                .takeUntil("[DONE]"::equals)
                .filter(data -> !"[DONE]".equals(data))
                .mapNotNull(this::deltaOf)
                .timeout(Duration.ofSeconds(askProperties.timeoutSeconds()))
                .onErrorMap(ex -> ex instanceof ForgeException ? ex
                        : new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                                "模型网关调用失败，请稍后重试", List.of(), ex));
    }

    private List<float[]> parseEmbeddings(JsonNode response, int expected) {
        if (response == null || !response.has("data")) {
            throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                    "向量化响应格式不合法");
        }
        List<float[]> vectors = new ArrayList<>();
        for (JsonNode item : response.get("data")) {
            JsonNode embedding = item.get("embedding");
            if (embedding == null || !embedding.isArray()) {
                throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                        "向量化响应缺少 embedding");
            }
            if (embedding.size() != knowledgeProperties.embeddingDimension()) {
                throw new ForgeException(ErrorCodes.EMBEDDING_DIMENSION_MISMATCH, HttpStatus.BAD_GATEWAY,
                        "向量维度与知识库配置不一致（期望 " + knowledgeProperties.embeddingDimension()
                                + "，实际 " + embedding.size() + "）");
            }
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < embedding.size(); i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            vectors.add(vector);
        }
        if (vectors.size() != expected) {
            throw new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                    "向量化返回条数与输入不一致");
        }
        return vectors;
    }

    private Mono<? extends Throwable> toGatewayError(
            org.springframework.web.reactive.function.client.ClientResponse response) {
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> {
                    log.warn("模型网关返回错误 status={} body={}", response.statusCode().value(),
                            body.length() > 300 ? body.substring(0, 300) : body);
                    return new ForgeException(ErrorCodes.MODEL_GATEWAY_UNAVAILABLE, HttpStatus.BAD_GATEWAY,
                            "模型网关调用失败（HTTP " + response.statusCode().value() + "）");
                });
    }

    private String deltaOf(String data) {
        try {
            JsonNode node = objectMapper.readTree(data);
            if (node.has("error")) {
                throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                        node.path("error").path("message").asText("模型生成失败"));
            }
            JsonNode choices = node.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                return null;
            }
            JsonNode content = choices.get(0).path("delta").get("content");
            return content == null || content.isNull() ? null : content.asText();
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            log.debug("忽略无法解析的模型流式片段");
            return null;
        }
    }

    private void tenantHeaders(HttpHeaders headers, TenantContext tenant) {
        headers.set("X-Forge-Tenant", tenant.tenantId().toString());
        if (tenant.userId() != null) {
            headers.set("X-Forge-User", tenant.userId().toString());
        }
        if (!tenant.roles().isEmpty()) {
            headers.set("X-Forge-Roles", String.join(",", tenant.roles()));
        }
    }

    public record ChatMessage(String role, String content) {
    }

    public record GatewayStatus(String provider, boolean mock, String note) {
    }

    private record CachedStatus(GatewayStatus status, long expiresAt) {
    }
}
