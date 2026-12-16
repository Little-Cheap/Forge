package com.forge.runtime.ask;

import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.gateway.ModelGatewayClient;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 供控制台标注当前模型供应商（Mock / OpenAI 兼容）与降级提示。 */
@RestController
@RequestMapping("/api/v1/ask")
public class AskMetaController {

    private final ModelGatewayClient gatewayClient;

    public AskMetaController(ModelGatewayClient gatewayClient) {
        this.gatewayClient = gatewayClient;
    }

    @GetMapping("/gateway-status")
    public Mono<ModelGatewayClient.GatewayStatus> gatewayStatus(ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> gatewayClient.status(actor.tenant()));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
