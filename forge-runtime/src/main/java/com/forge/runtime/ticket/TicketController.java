package com.forge.runtime.ticket;

import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.identity.MemberView;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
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
 * 工单接口。列表使用游标分页（sla / updated 两种排序），详情返回评论、事件与服务端抓取的会话快照。
 * 权限：普通用户只能看/评论自己的工单；坐席与管理员可看全部、指派、流转；
 * 跨租户或越权访问统一 404，不泄露存在性。
 */
@RestController
@RequestMapping("/api/v1/tickets")
public class TicketController {

    private final TicketService ticketService;
    private final AuditClient auditClient;

    public TicketController(TicketService ticketService, AuditClient auditClient) {
        this.ticketService = ticketService;
        this.auditClient = auditClient;
    }

    @PostMapping
    public Mono<ResponseEntity<TicketView>> create(@Valid @RequestBody CreateTicketRequest request,
                                                   ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> ticketService.create(actor, request))
                .map(ticket -> {
                    auditClient.record(actor, "ticket.create", "ticket", ticket.id(),
                            Map.of("ticketNo", ticket.ticketNo(), "type", ticket.type(),
                                    "priority", ticket.priority(), "source", ticket.source(),
                                    "hasSessionContext", ticket.sessionId() != null));
                    return ResponseEntity.status(HttpStatus.CREATED).body(ticket);
                });
    }

    @GetMapping
    public Mono<PageResponse<TicketView>> list(
            @RequestParam(defaultValue = "mine") String queue,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String assigneeId,
            @RequestParam(defaultValue = "sla") String sort,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String pageToken,
            ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> ticketService.list(tenant, queue, status, priority, type, source,
                assigneeId, sort, pageSize, pageToken));
    }

    @GetMapping("/stats")
    public Mono<TicketStats> stats(ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> ticketService.stats(tenant));
    }

    @GetMapping("/assignees")
    public Mono<List<MemberView>> assignees(ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> ticketService.assignees(tenant));
    }

    @GetMapping("/{id}")
    public Mono<TicketDetailView> detail(@PathVariable String id, ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> ticketService.detail(tenant, id));
    }

    @PostMapping("/{id}:assign")
    public Mono<TicketView> assign(@PathVariable String id,
                                   @Valid @RequestBody AssignTicketRequest request,
                                   ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> ticketService.assign(actor.tenant(), id, request))
                .map(ticket -> {
                    auditClient.record(actor, "ticket.assign", "ticket", ticket.id(),
                            Map.of("assigneeId", request.assigneeId() == null ? "" : request.assigneeId().toString(),
                                    "status", ticket.status()));
                    return ticket;
                });
    }

    @PostMapping("/{id}:transition")
    public Mono<TicketView> transition(@PathVariable String id,
                                       @Valid @RequestBody TransitionTicketRequest request,
                                       ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> ticketService.transition(actor.tenant(), id, request))
                .map(ticket -> {
                    auditClient.record(actor, "ticket.status.change", "ticket", ticket.id(),
                            Map.of("status", ticket.status(), "reopenCount", ticket.reopenCount()));
                    return ticket;
                });
    }

    @PostMapping("/{id}/comments")
    public Mono<ResponseEntity<TicketCommentView>> comment(@PathVariable String id,
                                                            @Valid @RequestBody CreateTicketCommentRequest request,
                                                            ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> ticketService.comment(actor.tenant(), id, request))
                .map(comment -> {
                    auditClient.record(actor, "ticket.comment.create", "ticket", id,
                            Map.of("visibility", comment.visibility(), "length", comment.body().length()));
                    return ResponseEntity.status(HttpStatus.CREATED).body(comment);
                });
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
