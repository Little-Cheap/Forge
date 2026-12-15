package com.forge.common.tenant;

import com.forge.common.web.RequestContextHolder;
import org.slf4j.MDC;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 栈的租户上下文入口。上下文同时写入 ThreadLocal、Exchange 属性与 Reactor Context，
 * 便于阻塞式适配层与响应式链路分别读取。
 */
public class TenantContextWebFilter implements WebFilter {

    private final DevTenantContextResolver resolver;
    private final boolean devMode;

    public TenantContextWebFilter(DevTenantContextResolver resolver, boolean devMode) {
        this.resolver = resolver;
        this.devMode = devMode;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!devMode) {
            return chain.filter(exchange);
        }
        TenantContext context = resolver.resolve(
                exchange.getRequest().getHeaders().getFirst(DevTenantContextResolver.TENANT_HEADER),
                exchange.getRequest().getHeaders().getFirst(DevTenantContextResolver.USER_HEADER),
                exchange.getRequest().getHeaders().getFirst(DevTenantContextResolver.ROLES_HEADER),
                exchange.getRequest().getHeaders().getFirst(DevTenantContextResolver.SESSION_HEADER));
        TenantContextHolder.set(context);
        exchange.getAttributes().put(TenantContext.class.getName(), context);
        MDC.put(RequestContextHolder.MDC_TENANT_ID, context.tenantId().toString());
        return chain.filter(exchange)
                .contextWrite(reactorContext -> TenantContextHolder.writeTo(reactorContext, context))
                .doFinally(signal -> {
                    TenantContextHolder.clear();
                    MDC.remove(RequestContextHolder.MDC_TENANT_ID);
                });
    }
}
