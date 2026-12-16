package com.forge.channel.message;

import com.forge.channel.audit.ChannelAuditClient;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 飞书群授权：新群默认按配置进入 pending，管理员在这里授权或停用。 */
@RestController
@RequestMapping("/api/v1/channel-groups")
public class ChannelGroupController {

    private final ChannelConversationService conversationService;
    private final ChannelAuditClient auditClient;

    public ChannelGroupController(ChannelConversationService conversationService,
                                  ChannelAuditClient auditClient) {
        this.conversationService = conversationService;
        this.auditClient = auditClient;
    }

    @GetMapping
    public Mono<List<ChannelConversationService.GroupView>> list(
            @RequestParam(defaultValue = "50") int pageSize, ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        requireAdmin(tenant);
        return blocking(() -> conversationService.groups(tenant, pageSize));
    }

    @PostMapping("/{chatId}:authorize")
    public Mono<Map<String, Object>> authorize(@PathVariable String chatId, ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        requireAdmin(tenant);
        return blocking(() -> {
            conversationService.authorizeGroup(tenant, chatId, true);
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.group.authorize",
                    "channel_group", chatId, Map.of("status", "active"));
            return Map.of("chatId", chatId, "status", "active");
        });
    }

    @PostMapping("/{chatId}:disable")
    public Mono<Map<String, Object>> disable(@PathVariable String chatId, ServerWebExchange exchange) {
        TenantContext tenant = TenantContextWebSupport.require(exchange);
        requireAdmin(tenant);
        return blocking(() -> {
            conversationService.authorizeGroup(tenant, chatId, false);
            auditClient.record(tenant, String.valueOf(tenant.userId()), "channel.group.disable",
                    "channel_group", chatId, Map.of("status", "invalid"));
            return Map.of("chatId", chatId, "status", "invalid");
        });
    }

    private void requireAdmin(TenantContext tenant) {
        if (!tenant.hasRole("channel_admin") && !tenant.hasRole("tenant_admin")
                && !tenant.hasRole("tenant_owner")) {
            throw ForgeException.forbidden("需要渠道管理员或租户管理员角色");
        }
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
