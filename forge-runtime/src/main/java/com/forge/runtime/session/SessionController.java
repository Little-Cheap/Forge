package com.forge.runtime.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.runtime.ask.AskAnswer;
import com.forge.runtime.ask.AskMessageView;
import com.forge.runtime.ask.AskService;
import com.forge.runtime.ask.AskSessionView;
import com.forge.runtime.ask.CreateSessionRequest;
import com.forge.runtime.ask.PreparedAnswer;
import com.forge.runtime.ask.SendMessageRequest;
import com.forge.runtime.ask.UpdateSessionRequest;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.config.AskProperties;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话与消息接口（P1 最小闭环）。
 *
 * <p>消息发送支持两种返回：显式 {@code Accept: text/event-stream} 走 SSE，
 * 否则返回一次性 JSON。答案与引用持久化后才发送 text.done，断线不会留下半条答案。
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private final AskService askService;
    private final AuditClient auditClient;
    private final ObjectMapper objectMapper;
    private final AskProperties askProperties;

    public SessionController(AskService askService, AuditClient auditClient, ObjectMapper objectMapper,
                             AskProperties askProperties) {
        this.askService = askService;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
        this.askProperties = askProperties;
    }

    @PostMapping
    public Mono<ResponseEntity<AskSessionView>> create(@Valid @RequestBody(required = false) CreateSessionRequest request,
                                                       ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        CreateSessionRequest effective = request == null ? new CreateSessionRequest(null, null) : request;
        return blocking(() -> askService.createSession(actor.tenant(), effective))
                .map(view -> {
                    auditClient.record(actor, "ask.session.create", "session", view.id(),
                            Map.of("channel", view.channel()));
                    return ResponseEntity.status(HttpStatus.CREATED).body(view);
                });
    }

    @GetMapping
    public Mono<List<AskSessionView>> list(@RequestParam(defaultValue = "20") int pageSize,
                                           ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> askService.listSessions(actor.tenant(), pageSize));
    }

    @GetMapping("/{id}")
    public Mono<AskSessionView> get(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> askService.getSession(actor.tenant(), id));
    }

    @PatchMapping("/{id}")
    public Mono<AskSessionView> update(@PathVariable String id,
                                       @Valid @RequestBody UpdateSessionRequest request,
                                       ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> askService.updateSession(actor.tenant(), id, request));
    }

    @DeleteMapping("/{id}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> {
            askService.deleteSession(actor.tenant(), id);
            auditClient.record(actor, "ask.session.delete", "session", id, Map.of());
            return ResponseEntity.noContent().build();
        });
    }

    @GetMapping("/{id}/messages")
    public Mono<List<AskMessageView>> messages(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> askService.listMessages(actor.tenant(), id));
    }

    @PostMapping("/{id}/messages")
    public Mono<Void> sendMessage(@PathVariable String id,
                                  @Valid @RequestBody SendMessageRequest request,
                                  ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        if (wantsSse(exchange)) {
            return Mono.fromCallable(() -> askService.prepare(actor, id, request.content()))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(prepared -> writeSse(exchange, actor, prepared));
        }
        return askService.answerOnce(actor, id, request.content())
                .flatMap(answer -> writeJson(exchange, answer));
    }

    private Mono<Void> writeSse(ServerWebExchange exchange, AuditActor actor, PreparedAnswer prepared) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.OK);
        response.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
        response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.getHeaders().set("X-Accel-Buffering", "no");
        return response.writeWith(Flux.fromIterable(initialEvents(prepared, actor))
                .concatWith(answerEvents(actor, prepared))
                .map(event -> toBuffer(response, event)));
    }

    private List<ServerSentEvent<String>> initialEvents(PreparedAnswer prepared, AuditActor actor) {
        Map<String, Object> started = new LinkedHashMap<>();
        started.put("sessionId", prepared.sessionId().toString());
        started.put("modelAlias", askProperties.modelAlias());
        started.put("provider", prepared.gateway().provider());
        started.put("mock", prepared.gateway().mock());
        started.put("requestId", actor.requestId());
        Map<String, Object> retrieval = new LinkedHashMap<>();
        retrieval.put("citations", prepared.citations());
        retrieval.put("topScore", prepared.topScore());
        retrieval.put("fallback", prepared.fallback());
        AtomicLong seq = new AtomicLong();
        return List.of(
                event(seq, "run.started", started),
                event(seq, "retrieval.completed", retrieval));
    }

    private Flux<ServerSentEvent<String>> answerEvents(AuditActor actor, PreparedAnswer prepared) {
        AtomicLong seq = new AtomicLong(2);
        StringBuilder accumulator = new StringBuilder();
        AtomicReference<AskMessageView> saved = new AtomicReference<>();

        Flux<ServerSentEvent<String>> deltas = askService.stream(prepared)
                .filter(delta -> delta != null && !delta.isEmpty())
                .map(delta -> {
                    accumulator.append(delta);
                    return event(seq, "text.delta", Map.of("delta", delta));
                });

        Mono<ServerSentEvent<String>> done = Mono.defer(() -> {
            String text = accumulator.toString();
            return Mono.fromCallable(() -> askService.persist(actor, prepared, text))
                    .subscribeOn(Schedulers.boundedElastic())
                    .map(message -> {
                        saved.set(message);
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("messageId", message.id());
                        data.put("text", message.content());
                        data.put("citations", message.citations());
                        data.put("confidence", message.confidence());
                        data.put("mock", message.mock());
                        data.put("model", message.model());
                        data.put("fallback", prepared.fallback());
                        data.put("latencyMs", message.latencyMs());
                        return event(seq, "text.done", data);
                    });
        });

        Mono<ServerSentEvent<String>> completed = Mono.fromCallable(() -> {
            AskMessageView message = saved.get();
            Map<String, Object> usage = Map.of(
                    "inputTokens", prepared.estimatedInputTokens(),
                    "outputTokens", Math.max(1, accumulator.length() / 4),
                    "estimated", true);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", "succeeded");
            data.put("sessionId", prepared.sessionId().toString());
            data.put("messageId", message == null ? null : message.id());
            data.put("fallback", prepared.fallback());
            data.put("usage", usage);
            return event(seq, "run.completed", data);
        }).subscribeOn(Schedulers.boundedElastic());

        return deltas.concatWith(done).concatWith(completed)
                .onErrorResume(error -> {
                    askService.auditFailure(actor, prepared, error);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("code", error instanceof ForgeException forge
                            ? forge.getCode() : ErrorCodes.INTERNAL_ERROR);
                    data.put("message", error instanceof ForgeException forge
                            ? forge.getMessage() : "回答生成失败，请稍后重试");
                    data.put("retryable", true);
                    return Flux.just(event(seq, "run.failed", data));
                });
    }

    private Mono<Void> writeJson(ServerWebExchange exchange, AskAnswer answer) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(answer);
            ServerHttpResponse response = exchange.getResponse();
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            DataBuffer buffer = response.bufferFactory().wrap(bytes);
            return response.writeWith(Mono.just(buffer));
        } catch (Exception ex) {
            return Mono.error(ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "响应序列化失败", ex));
        }
    }

    private DataBuffer toBuffer(ServerHttpResponse response, ServerSentEvent<String> event) {
        String frame = "id: " + event.id() + "\nevent: " + event.event() + "\ndata: " + event.data() + "\n\n";
        return response.bufferFactory().wrap(frame.getBytes(StandardCharsets.UTF_8));
    }

    private ServerSentEvent<String> event(AtomicLong seq, String type, Map<String, Object> data) {
        return ServerSentEvent.<String>builder(toJson(data))
                .id(String.valueOf(seq.incrementAndGet()))
                .event(type)
                .build();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "事件序列化失败", ex);
        }
    }

    private static boolean wantsSse(ServerWebExchange exchange) {
        return exchange.getRequest().getHeaders().getAccept().stream()
                .anyMatch(mediaType -> "text".equalsIgnoreCase(mediaType.getType())
                        && "event-stream".equalsIgnoreCase(mediaType.getSubtype()));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
