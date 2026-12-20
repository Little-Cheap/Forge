package com.forge.runtime.workflow;

import com.forge.contracts.common.PageResponse;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunCreateRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunDetailView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowRunView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerResult;
import com.forge.runtime.audit.AuditActor;
import jakarta.validation.Valid;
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
 * 工作流运行接口：手动触发、运行列表、轨迹详情、取消与断点续跑。
 * 手动触发需登录用户；定义仍由 forge-api 提供已发布快照。
 */
@RestController
@RequestMapping("/api/v1/workflow-runs")
public class WorkflowController {

    private final WorkflowRunService runService;

    public WorkflowController(WorkflowRunService runService) {
        this.runService = runService;
    }

    @PostMapping
    public Mono<ResponseEntity<WorkflowTriggerResult>> trigger(
            @Valid @RequestBody WorkflowRunCreateRequest request, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.createManual(actor, request))
                .map(result -> ResponseEntity.status(result.created() ? HttpStatus.ACCEPTED
                        : HttpStatus.OK).body(result));
    }

    @GetMapping
    public Mono<PageResponse<WorkflowRunView>> list(
            @RequestParam(required = false) String workflowId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.list(actor.tenant(), workflowId, status, page, pageSize));
    }

    @GetMapping("/{id}")
    public Mono<WorkflowRunDetailView> detail(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.detail(actor.tenant(), id));
    }

    @PostMapping("/{id}:cancel")
    public Mono<WorkflowRunView> cancel(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.cancel(actor, id));
    }

    @PostMapping("/{id}:resume")
    public Mono<WorkflowRunView> resume(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> runService.resume(actor, id));
    }

    private static <T> Mono<T> blocking(java.util.function.Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
