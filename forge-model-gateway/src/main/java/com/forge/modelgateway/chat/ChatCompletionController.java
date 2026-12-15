package com.forge.modelgateway.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.spi.model.ModelProviderPort;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
 * OpenAI 兼容 chat/completions。M0 仅接 Mock Provider，但按网关契约返回
 * X-Forge-Model、SSE 流式与 usage；M2 替换 Provider 不改接口。
 */
@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionController.class);

    private final ModelProviderPort provider;
    private final MockModelProperties mockProperties;
    private final ObjectMapper objectMapper;

    public ChatCompletionController(ModelProviderPort provider, MockModelProperties mockProperties,
                                     ObjectMapper objectMapper) {
        this.provider = provider;
        this.mockProperties = mockProperties;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/chat/completions")
    public Mono<Void> chat(@RequestBody ChatCompletionRequest request, ServerWebExchange exchange) {
        TenantContext context = TenantContextWebSupport.require(exchange);
        validate(request);
        String alias = request.model() == null || request.model().isBlank() ? "forge-standard" : request.model();
        ModelProviderPort.ModelResponse response = provider.chat(toModelRequest(alias, request));

        ServerHttpResponse httpResponse = exchange.getResponse();
        httpResponse.getHeaders().set("X-Forge-Model", response.provider() + "/" + response.model());
        log.info("模型调用 tenant={} alias={} stream={}", context.tenantId(), alias,
                Boolean.TRUE.equals(request.stream()));

        if (Boolean.TRUE.equals(request.stream())) {
            httpResponse.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            httpResponse.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-cache");
            return httpResponse.writeWith(streamBody(httpResponse, response, alias));
        }
        httpResponse.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return httpResponse.writeWith(Mono.just(buffer(httpResponse, toJson(toCompletionBody(alias, response)))));
    }

    private Flux<DataBuffer> streamBody(ServerHttpResponse httpResponse,
                                       ModelProviderPort.ModelResponse response, String alias) {
        String completionId = "chatcmpl_" + Instant.now().toEpochMilli();
        List<String> frames = new ArrayList<>();
        for (String chunk : split(response.content())) {
            frames.add(sseFrame(completionId, alias, Map.of("content", chunk), null));
        }
        frames.add(sseFrame(completionId, alias, Map.of(), "stop"));
        frames.add("data: [DONE]\n\n");
        return Flux.fromIterable(frames)
                .concatMap(frame -> Mono.delay(Duration.ofMillis(mockProperties.getDelayMs()))
                        .thenReturn(buffer(httpResponse, frame)));
    }

    private String sseFrame(String completionId, String alias, Map<String, Object> delta, String finishReason) {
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
        return "data: " + toJson(body) + "\n\n";
    }

    private Map<String, Object> toCompletionBody(String alias, ModelProviderPort.ModelResponse response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl_" + Instant.now().toEpochMilli());
        body.put("object", "chat.completion");
        body.put("created", Instant.now().getEpochSecond());
        body.put("model", alias);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", response.content());
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", response.finishReason());
        body.put("choices", List.of(choice));
        ModelProviderPort.ModelUsage usage = response.usage();
        body.put("usage", Map.of(
                "prompt_tokens", usage.inputTokens(),
                "completion_tokens", usage.outputTokens(),
                "total_tokens", usage.inputTokens() + usage.outputTokens()));
        return body;
    }

    private ModelProviderPort.ModelRequest toModelRequest(String alias, ChatCompletionRequest request) {
        List<ModelProviderPort.ModelMessage> messages = request.messages() == null
                ? List.of()
                : request.messages().stream()
                        .map(message -> new ModelProviderPort.ModelMessage(message.role(), message.content()))
                        .toList();
        return new ModelProviderPort.ModelRequest(alias, alias, messages, List.of(),
                request.temperature(), request.maxTokens(), Map.of());
    }

    private void validate(ChatCompletionRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) {
            throw ForgeException.badRequest("INVALID_ARGUMENT", "messages 不能为空");
        }
    }

    private DataBuffer buffer(ServerHttpResponse response, String payload) {
        return response.bufferFactory().wrap(payload.getBytes(StandardCharsets.UTF_8));
    }

    private List<String> split(String content) {
        int size = 8;
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < content.length(); i += size) {
            chunks.add(content.substring(i, Math.min(content.length(), i + size)));
        }
        return chunks.isEmpty() ? List.of("") : chunks;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal("INTERNAL_ERROR", "响应序列化失败", ex);
        }
    }
}
