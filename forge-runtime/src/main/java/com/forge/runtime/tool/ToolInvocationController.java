package com.forge.runtime.tool;

import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.mcp.McpDtos.ToolInvocationView;
import com.forge.runtime.audit.AuditActor;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 工具调用日志接口，供控制台调用审计页使用。 */
@RestController
@RequestMapping("/api/v1/tool-invocations")
public class ToolInvocationController {

    private final ToolInvocationService service;

    public ToolInvocationController(ToolInvocationService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResponse<ToolInvocationView>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String toolRef,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return Mono.fromSupplier(() -> service.list(tenant, status, toolRef, page, pageSize))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/{id}")
    public Mono<ToolInvocationView> detail(@PathVariable UUID id, ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        return Mono.fromSupplier(() -> service.detail(tenant, id))
                .subscribeOn(Schedulers.boundedElastic());
    }
}
