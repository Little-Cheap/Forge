package com.forge.runtime.ask;

import com.forge.runtime.audit.AuditActor;
import jakarta.validation.Valid;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 答案反馈：与 Web / 渠道共用同一份反馈数据。 */
@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {

    private final AskService askService;

    public MessageController(AskService askService) {
        this.askService = askService;
    }

    @PostMapping("/{id}/feedback")
    public Mono<AskMessageView> feedback(@PathVariable String id,
                                         @Valid @RequestBody FeedbackRequest request,
                                         ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> askService.feedback(actor, id, request));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
