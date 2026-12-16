package com.forge.runtime.run;

import com.forge.contracts.common.PageResponse;
import com.forge.contracts.run.CreateRunRequest;
import com.forge.contracts.run.RunDetailView;
import com.forge.contracts.run.RunEventView;
import com.forge.contracts.run.RunView;
import com.forge.runtime.audit.AuditActor;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 运行编排接口：创建 Run、列表、追踪详情、事件回放、取消与断点续跑。
 * 创建即入队返回 202，执行在运行时线程池中进行，控制台轮询详情。
 */
@RestController
@RequestMapping("/api/v1/runs")
public class RunController {

    private final RunService runService;

    public RunController(RunService runService) {
        this.runService = runService;
    }

    @PostMapping
    public Mono<ResponseEntity<RunView>> create(@Valid @RequestBody CreateRunRequest request,
                                                ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.create(actor, request))
                .map(run -> ResponseEntity.status(HttpStatus.ACCEPTED).body(run));
    }

    @GetMapping
    public Mono<PageResponse<RunView>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String teamId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.list(actor.tenant(), status, teamId, page, pageSize));
    }

    @GetMapping("/{id}")
    public Mono<RunDetailView> detail(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.detail(actor.tenant(), id));
    }

    @GetMapping("/{id}/events")
    public Mono<List<RunEventView>> events(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.events(actor.tenant(), id));
    }

    @PostMapping("/{id}:cancel")
    public Mono<RunView> cancel(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.cancel(actor, id));
    }

    @PostMapping("/{id}:resume")
    public Mono<RunView> resume(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.resume(actor, id));
    }

    private static <T> Mono<T> blocking(java.util.function.Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
