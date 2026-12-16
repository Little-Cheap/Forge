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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * <p>M0 的 Mock 行为保留；P1 增加 OpenAI 兼容 Provider 与真实流式透传；
 * P6 支持 tools / tool_choice 请求与 tool_calls 响应（流式与非流式）。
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
                .map(message -> new GatewayProvider.Message(message.role(), message.content(),
                        toProviderCalls(message.toolCalls()), message.toolCallId(), message.name()))
                .toList();
        List<GatewayProvider.ToolSpec> tools = toProviderTools(request.tools());
        String toolChoice = request.toolChoiceMode();

        ServerHttpResponse httpResponse = exchange.getResponse();
        httpResponse.getHeaders().set("X-Forge-Model", router.activeProvider().id() + "/" + model);
        httpResponse.getHeaders().set("X-Forge-Provider", router.activeProvider().id());
        httpResponse.getHeaders().set("X-Forge-Mock", String.valueOf(router.mockMode()));
        httpResponse.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-cache");
        log.info("模型调用 tenant={} alias={} provider={} stream={} tools={}", context.tenantId(), alias,
                router.activeProvider().id(), Boolean.TRUE.equals(request.stream()), tools.size());

        if (Boolean.TRUE.equals(request.stream())) {
            Flux<GatewayProvider.ChatChunk> stream = router.streamChat(alias, messages,
                    request.temperature(), request.maxTokens(), tools, toolChoice);
            httpResponse.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            return httpResponse.writeWith(streamFrames(httpResponse, stream, alias, request));
        }
        GatewayProvider.ChatResult result = router.complete(alias, messages, request.temperature(),
                request.maxTokens(), tools, toolChoice);
        String json = toJson(toCompletionBody(alias, result, request));
        httpResponse.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return httpResponse.writeWith(Mono.just(buffer(httpResponse, json)));
    }

    private List<GatewayProvider.ToolCall> toProviderCalls(List<ChatCompletionRequest.ToolCall> calls) {
        if (calls == null || calls.isEmpty()) {
            return List.of();
        }
        List<GatewayProvider.ToolCall> result = new ArrayList<>();
        for (ChatCompletionRequest.ToolCall call : calls) {
            if (call == null || call.function() == null) {
                continue;
            }
            result.add(new GatewayProvider.ToolCall(call.id(), call.function().name(),
                    call.function().arguments() == null ? "{}" : call.function().arguments()));
        }
        return result;
    }

    private List<GatewayProvider.ToolSpec> toProviderTools(List<ChatCompletionRequest.ToolDefinition> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        List<GatewayProvider.ToolSpec> result = new ArrayList<>();
        for (ChatCompletionRequest.ToolDefinition tool : tools) {
            if (tool == null || tool.function() == null || tool.function().name() == null
                    || tool.function().name().isBlank()) {
                continue;
            }
            result.add(new GatewayProvider.ToolSpec(tool.function().name(),
                    tool.function().description(), tool.function().parameters()));
        }
        return result;
    }

    private Flux<DataBuffer> streamFrames(ServerHttpResponse httpResponse,
                                          Flux<GatewayProvider.ChatChunk> stream,
                                          String alias, ChatCompletionRequest request) {
        String completionId = "chatcmpl_" + Instant.now().toEpochMilli();
        Flux<DataBuffer> deltas = stream.concatMap(chunk -> {
            List<DataBuffer> frames = new ArrayList<>();
            if (chunk.content() != null && !chunk.content().isEmpty()) {
                frames.add(buffer(httpResponse,
                        sseFrame(completionId, alias, Map.of("content", chunk.content()), null, null)));
            }
            if (chunk.toolCalls() != null && !chunk.toolCalls().isEmpty()) {
                frames.add(buffer(httpResponse, sseFrame(completionId, alias,
                        Map.of("tool_calls", toolCallDeltas(chunk.toolCalls())), null, null)));
            }
            if (chunk.finishReason() != null) {
                frames.add(buffer(httpResponse, sseFrame(completionId, alias, Map.of(),
                        chunk.finishReason(), estimateUsage(request))));
            }
            return Flux.fromIterable(frames);
        });
        Flux<DataBuffer> tail = Flux.just(buffer(httpResponse, "data: [DONE]\n\n"));
        return deltas.concatWith(tail)
                .onErrorResume(error -> Flux.just(
                        buffer(httpResponse, "data: " + toJson(Map.of("error", Map.of(
                                "message", safeMessage(error),
                                "type", error instanceof ForgeException forge ? forge.getCode() : "provider_error")))
                                + "\n\n"),
                        buffer(httpResponse, "data: [DONE]\n\n")));
    }

    private List<Map<String, Object>> toolCallDeltas(List<GatewayProvider.ToolCallDelta> deltas) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (GatewayProvider.ToolCallDelta delta : deltas) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", delta.index());
            if (delta.id() != null) {
                item.put("id", delta.id());
                item.put("type", "function");
            }
            Map<String, Object> function = new LinkedHashMap<>();
            if (delta.name() != null) {
                function.put("name", delta.name());
            }
            if (delta.arguments() != null) {
                function.put("arguments", delta.arguments());
            }
            item.put("function", function);
            result.add(item);
        }
        return result;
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

    private Map<String, Object> toCompletionBody(String alias, GatewayProvider.ChatResult result,
                                                 ChatCompletionRequest request) {
        return ChatCompletionResponses.completion(alias, router.activeProvider().id(),
                router.mockMode(), result, estimateTokens(request));
    }

    private Map<String, Object> estimateUsage(ChatCompletionRequest request) {
        long inputTokens = estimateTokens(request);
        return Map.of("prompt_tokens", inputTokens, "completion_tokens", 0,
                "total_tokens", inputTokens);
    }

    private long estimateTokens(ChatCompletionRequest request) {
        long chars = request.messages().stream()
                .filter(message -> message != null && message.content() != null)
                .mapToLong(message -> message.content().length())
                .sum();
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
