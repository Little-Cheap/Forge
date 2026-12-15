package com.forge.common.tenant;

import org.springframework.web.server.ServerWebExchange;

/** 从 WebFlux 请求中读取由过滤器写入的租户上下文。 */
public final class TenantContextWebSupport {

    private TenantContextWebSupport() {
    }

    public static TenantContext require(ServerWebExchange exchange) {
        TenantContext context = exchange.getAttribute(TenantContext.class.getName());
        if (context == null) {
            throw new TenantContextHolder.TenantContextMissingException();
        }
        return context;
    }
}
