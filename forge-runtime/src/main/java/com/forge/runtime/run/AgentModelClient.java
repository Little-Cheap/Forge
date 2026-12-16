package com.forge.runtime.run;

import com.fasterxml.jackson.databind.JsonNode;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import java.time.Duration;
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

    public ModelResult complete(TenantContext tenant, String alias, String systemPrompt,
                                String userPrompt, double temperature, int maxOutputTokens) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", alias);
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt == null ? "" : systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        body.put("stream", false);
        body.put("temperature", temperature);
        body.put("max_tokens", maxOutputTokens);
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

    private ModelResult parse(ResponseEntity<JsonNode> entity) {
        JsonNode body = entity.getBody();
        JsonNode choices = body.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型响应缺少 choices");
        }
        JsonNode message = choices.get(0).path("message");
        String text = message.path("content").asText("");
        if (text.isBlank()) {
            throw new ForgeException(ErrorCodes.MODEL_PROVIDER_ERROR, HttpStatus.BAD_GATEWAY,
                    "模型返回空内容");
        }
        JsonNode usage = body.path("usage");
        long tokenIn = usage.path("prompt_tokens").asLong(estimateTokens(text));
        long tokenOut = usage.path("completion_tokens").asLong(Math.max(1, text.length() / 4));
        String mockHeader = entity.getHeaders().getFirst("X-Forge-Mock");
        boolean mock = mockHeader != null ? Boolean.parseBoolean(mockHeader)
                : body.path("x_forge").path("mock").asBoolean(false);
        return new ModelResult(text, tokenIn, tokenOut, mock);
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
}
