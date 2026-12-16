package com.forge.channel.identity;

import com.forge.channel.audit.ChannelAuditClient;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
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

/** 渠道身份绑定查询与手工绑定；写操作要求渠道管理员并落审计。 */
@RestController
@RequestMapping("/api/v1/channel-identities")
public class ChannelIdentityController {

    private final ChannelIdentityService identityService;
    private final ChannelAuditClient auditClient;

    public ChannelIdentityController(ChannelIdentityService identityService,
                                     ChannelAuditClient auditClient) {
        this.identityService = identityService;
        this.auditClient = auditClient;
    }

    @GetMapping
    public Mono<List<ChannelIdentityView>> list(@RequestParam(required = false) String status,
                                                @RequestParam(defaultValue = "50") int pageSize,
                                                ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> identityService.list(tenant, status, pageSize));
    }

    @PostMapping("/{id}:bind")
    public Mono<ChannelIdentityView> bind(@PathVariable String id,
                                          @Valid @RequestBody BindIdentityRequest request,
                                          ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        return blocking(() -> {
            ChannelIdentityView view = identityService.manualBind(tenant, id, request.userId());
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.identity.bind",
                    "channel_identity", view.id(), Map.of("userId", request.userId().toString(),
                            "bindStatus", view.bindStatus(), "bindMethod", view.bindMethod()));
            return view;
        });
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }

    public record BindIdentityRequest(@NotNull(message = "平台用户 ID 不能为空") UUID userId) {
    }
}
