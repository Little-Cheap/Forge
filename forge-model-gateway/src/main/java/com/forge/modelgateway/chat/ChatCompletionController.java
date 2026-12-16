package com.forge.modelgateway.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import com.forge.modelgateway.provider.GatewayProvider;
import com.forge.modelgateway.routing.ModelRouter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * OpenAI 兼容 chat/completions。
 *
 * <p>M0 的 Mock 行为保留；P1 增加 OpenAI 兼容 Provider 与真实流式透传。
 * 网关是模型调用的唯一出口，运行时只见别名，不见供应商模型名与密钥。
 */
@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionController.class);

    private final ModelRouter router;
    private final ObjectMapper objectMapper;

    public ChatCompletionController(ModelRouter router, ObjectMapper objectMapper) {
        this.router = router;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/chat/completions")
    public Mono<Void> chat(@RequestBody ChatCompletionRequest request, ServerWebExchange exchange) {
        TenantContext context = TenantContextWebSupport.require(exchange);
        validate(request);
        String alias = request.model() == null || request.model().isBlank() ? "forge-standard" : request.model();
        String model = router.chatModel(alias);
        List<GatewayProvider.Message> messages = request.messages().stream()
                .map(message -> new GatewayProvider.Message(message.role(), message.content()))
                .toList();

        ServerHttpResponse httpResponse = exchange.getResponse();
        httpResponse.getHeaders().set("X-Forge-Model", router.activeProvider().id() + "/" + model);
        httpResponse.getHeaders().set("X-Forge-Provider", router.activeProvider().id());
        httpResponse.getHeaders().set("X-Forge-Mock", String.valueOf(router.mockMode()));
        httpResponse.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-cache");
        log.info("模型调用 tenant={} alias={} provider={} stream={}", context.tenantId(), alias,
                router.activeProvider().id(), Boolean.TRUE.equals(request.stream()));

        Flux<String> stream = router.streamChat(alias, messages, request.temperature(), request.maxTokens());
        if (Boolean.TRUE.equals(request.stream())) {
            httpResponse.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            return httpResponse.writeWith(streamFrames(httpResponse, stream, alias, request));
        }
        return stream.collect(Collectors.joining())
                .map(content -> toCompletionBody(alias, content, request))
                .map(this::toJson)
                .map(json -> buffer(httpResponse, json))
                .flatMap(buffer -> {
                    httpResponse.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    return httpResponse.writeWith(Mono.just(buffer));
                });
    }

    private Flux<DataBuffer> streamFrames(ServerHttpResponse httpResponse, Flux<String> stream,
                                          String alias, ChatCompletionRequest request) {
        String completionId = "chatcmpl_" + Instant.now().toEpochMilli();
        Flux<DataBuffer> deltas = stream
                .filter(chunk -> chunk != null && !chunk.isEmpty())
                .map(chunk -> buffer(httpResponse,
                        sseFrame(completionId, alias, Map.of("content", chunk), null, null)));
        Flux<DataBuffer> tail = Flux.defer(() -> {
            Map<String, Object> usage = Map.of(
                    "prompt_tokens", estimateTokens(request.messages().stream()
                            .map(ChatCompletionRequest.ChatMessage::content).toList()),
                    "completion_tokens", 0,
                    "total_tokens", estimateTokens(request.messages().stream()
                            .map(ChatCompletionRequest.ChatMessage::content).toList()));
            return Flux.just(
                    buffer(httpResponse, sseFrame(completionId, alias, Map.of(), "stop", usage)),
                    buffer(httpResponse, "data: [DONE]\n\n"));
        });
        return deltas.concatWith(tail)
                .onErrorResume(error -> Flux.just(
                        buffer(httpResponse, "data: " + toJson(Map.of("error", Map.of(
                                "message", safeMessage(error),
                                "type", error instanceof ForgeException forge ? forge.getCode() : "provider_error")))
                                + "\n\n"),
                        buffer(httpResponse, "data: [DONE]\n\n")));
    }

    private String sseFrame(String completionId, String alias, Map<String, Object> delta, String finishReason,
                            Map<String, Object> usage) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", completionId);
        body.put("object", "chat.completion.chunk");
        body.put("created", Instant.now().getEpochSecond());
        body.put("model", alias);
        body.put("choices", List.of(choice));
        if (usage != null) {
            body.put("usage", usage);
        }
        return "data: " + toJson(body) + "\n\n";
    }

    private Map<String, Object> toCompletionBody(String alias, String content, ChatCompletionRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl_" + Instant.now().toEpochMilli());
        body.put("object", "chat.completion");
        body.put("created", Instant.now().getEpochSecond());
        body.put("model", alias);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        body.put("choices", List.of(choice));
        long inputTokens = estimateTokens(request.messages().stream()
                .map(ChatCompletionRequest.ChatMessage::content).toList());
        long outputTokens = Math.max(1, content.length() / 4);
        body.put("usage", Map.of(
                "prompt_tokens", inputTokens,
                "completion_tokens", outputTokens,
                "total_tokens", inputTokens + outputTokens));
        body.put("x_forge", Map.of(
                "alias", alias,
                "provider", router.activeProvider().id(),
                "mock", router.mockMode(),
                "estimatedUsage", true));
        return body;
    }

    private long estimateTokens(List<String> texts) {
        long chars = texts.stream().filter(text -> text != null).mapToLong(String::length).sum();
        return Math.max(1, chars / 4);
    }

    private void validate(ChatCompletionRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "messages 不能为空");
        }
    }

    private String safeMessage(Throwable error) {
        return error instanceof ForgeException forge ? forge.getMessage() : "模型调用失败，请稍后重试";
    }

    private DataBuffer buffer(ServerHttpResponse response, String payload) {
        return response.bufferFactory().wrap(payload.getBytes(StandardCharsets.UTF_8));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "响应序列化失败", ex);
        }
    }
}
