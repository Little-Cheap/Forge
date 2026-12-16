package com.forge.common.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.error.ForgeProblems;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet 栈统一会话鉴权：只认 HttpOnly Cookie 中的平台会话令牌。
 * 公开路径（登录、OIDC 回调、健康检查）之外的用户接口未登录一律 401。
 */
public class SessionAuthServletFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SessionAuthServletFilter.class);

    private final SessionTokenService tokenService;
    private final ObjectMapper objectMapper;

    public SessionAuthServletFilter(SessionTokenService tokenService, ObjectMapper objectMapper) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!AuthPaths.isProtectedApi(path) || AuthPaths.isPublic(path)) {
            chain.doFilter(request, response);
            return;
        }
        String token = AuthCookies.findSession(request).orElse(null);
        if (token == null) {
            writeProblem(request, response, ForgeException.unauthorized("未登录或会话已失效"));
            return;
        }
        SessionPrincipal principal;
        try {
            principal = tokenService.verify(token);
        } catch (ForgeException ex) {
            writeProblem(request, response, ex);
            return;
        }
        if (AuthCookies.requiresCsrf(request.getMethod())) {
            String csrfCookie = AuthCookies.findCsrf(request).orElse(null);
            String csrfHeader = request.getHeader(AuthCookies.CSRF_HEADER);
            if (!AuthCookies.csrfMatches(csrfCookie, csrfHeader)) {
                writeProblem(request, response, ForgeException.forbidden("CSRF 校验失败，请刷新页面后重试"));
                return;
            }
        }
        TenantContext context = principal.toTenantContext(RequestContextHolder.traceId());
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

    private void writeProblem(HttpServletRequest request, HttpServletResponse response, ForgeException ex)
            throws IOException {
        log.debug("会话鉴权拒绝 path={} code={}", request.getRequestURI(), ex.getCode());
        response.setStatus(ex.getStatus().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ForgeProblems.of(ex,
                request.getRequestURI(), RequestContextHolder.traceId()));
    }
}
