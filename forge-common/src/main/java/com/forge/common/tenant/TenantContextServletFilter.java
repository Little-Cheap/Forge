package com.forge.common.tenant;

import com.forge.common.web.RequestContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet 栈的租户上下文入口。dev 模式从请求头解析，生产由 JWT 资源服务器替换（M1）。
 */
public class TenantContextServletFilter extends OncePerRequestFilter {

    private final DevTenantContextResolver resolver;
    private final boolean devMode;

    public TenantContextServletFilter(DevTenantContextResolver resolver, boolean devMode) {
        this.resolver = resolver;
        this.devMode = devMode;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!devMode) {
            chain.doFilter(request, response);
            return;
        }
        TenantContext context = resolver.resolve(
                request.getHeader(DevTenantContextResolver.TENANT_HEADER),
                request.getHeader(DevTenantContextResolver.USER_HEADER),
                request.getHeader(DevTenantContextResolver.ROLES_HEADER),
                request.getHeader(DevTenantContextResolver.SESSION_HEADER));
        TenantContext previous = TenantContextHolder.current();
        TenantContextHolder.set(context);
        request.setAttribute(TenantContext.class.getName(), context);
        MDC.put(RequestContextHolder.MDC_TENANT_ID, context.tenantId().toString());
        try {
            chain.doFilter(request, response);
        } finally {
            if (previous == null) {
                TenantContextHolder.clear();
                MDC.remove(RequestContextHolder.MDC_TENANT_ID);
            } else {
                TenantContextHolder.set(previous);
            }
        }
    }
}
