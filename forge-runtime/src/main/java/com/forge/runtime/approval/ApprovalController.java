package com.forge.runtime.approval;

import com.forge.common.audit.Audited;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.mcp.McpDtos.ApprovalDecisionRequest;
import com.forge.contracts.mcp.McpDtos.ApprovalView;
import com.forge.runtime.audit.AuditActor;
import jakarta.validation.Valid;
import java.util.UUID;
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

/** 审批队列与决策接口。发起人不能自批，高风险默认需要两名不同审批人。 */
@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    private final ApprovalService service;

    public ApprovalController(ApprovalService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResponse<ApprovalView>> list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> service.list(tenant, status, page, pageSize));
    }

    @GetMapping("/{id}")
    public Mono<ApprovalView> detail(@PathVariable UUID id, ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> service.detail(tenant, id));
    }

    @PostMapping("/{id}/decision")
    @Audited(action = "approval.decision", resourceType = "approval")
    public Mono<ApprovalView> decide(@PathVariable UUID id,
                                     @Valid @RequestBody ApprovalDecisionRequest request,
                                     ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return blocking(() -> service.decide(tenant, id, request));
    }

    private static <T> Mono<T> blocking(java.util.function.Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
