package com.forge.runtime.audit;

import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextWebSupport;
import com.forge.common.web.RequestContextHolder;
import org.springframework.web.server.ServerWebExchange;

/** 一次写操作的审计主体：租户、用户与请求关联 ID，跨线程传递时不会丢失。 */
public record AuditActor(TenantContext tenant, String requestId, String traceId) {

    public static AuditActor of(ServerWebExchange exchange) {
        return new AuditActor(
                TenantContextWebSupport.require(exchange),
                RequestContextHolder.requestId(),
                RequestContextHolder.traceId());
    }
}
