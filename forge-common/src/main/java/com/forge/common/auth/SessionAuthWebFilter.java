package com.forge.common.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.error.ForgeProblems;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import java.util.Set;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 服务的统一会话鉴权：从 HttpOnly Cookie 读取平台会话令牌并本地校验。
 *
 * <p>不再信任任何 X-Forge 身份头。内部服务接口（/internal/**）由各服务校验内部令牌后
 * 显式建立租户上下文；渠道回调（/channels/**）由渠道验签逻辑处理。
 */
public class SessionAuthWebFilter implements WebFilter {

    private static final Logger log = LoggerFactory.getLogger(SessionAuthWebFilter.class);

    private final SessionTokenService tokenService;
    private final ObjectMapper objectMapper;
    private final Set<String> publicPrefixes;
    private final BiConsumer<TenantContext, String> deniedAuditor;

    public SessionAuthWebFilter(SessionTokenService tokenService, ObjectMapper objectMapper,
                                Set<String> publicPrefixes,
                                BiConsumer<TenantContext, String> deniedAuditor) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
        this.publicPrefixes = publicPrefixes == null ? Set.of() : Set.copyOf(publicPrefixes);
        this.deniedAuditor = deniedAuditor;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (!AuthPaths.isProtectedApi(path) || isPublic(path)) {
            return chain.filter(exchange);
        }
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(AuthCookies.SESSION_COOKIE);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank()) {
            return unauthorized(exchange, "未登录或会话已失效");
        }
        SessionPrincipal principal;
        try {
            principal = tokenService.verify(cookie.getValue());
        } catch (ForgeException ex) {
            return unauthorized(exchange, ex.getMessage());
        }
        TenantContext context = principal.toTenantContext(RequestContextHolder.traceId());
        if (AuthCookies.requiresCsrf(exchange.getRequest().getMethod().name())) {
            HttpCookie csrf = exchange.getRequest().getCookies().getFirst(AuthCookies.CSRF_COOKIE);
            String header = exchange.getRequest().getHeaders().getFirst(AuthCookies.CSRF_HEADER);
            if (csrf == null || !AuthCookies.csrfMatches(csrf.getValue(), header)) {
                if (deniedAuditor != null) {
                    try {
                        deniedAuditor.accept(context, path);
                    } catch (RuntimeException ex) {
                        log.warn("CSRF 越权审计失败 path={}：{}", path, ex.getMessage());
                    }
                }
                return problem(exchange, ForgeException.forbidden("CSRF 校验失败，请刷新页面后重试"));
            }
        }
        TenantContextHolder.set(context);
        exchange.getAttributes().put(TenantContext.class.getName(), context);
        MDC.put(RequestContextHolder.MDC_TENANT_ID, context.tenantId().toString());
        return chain.filter(exchange)
                .contextWrite(reactorContext -> TenantContextHolder.writeTo(reactorContext, context))
                .doFinally(signal -> {
                    try {
                        HttpStatus status = exchange.getResponse().getStatusCode() == null
                                ? null : HttpStatus.resolve(exchange.getResponse().getStatusCode().value());
                        if (status == HttpStatus.FORBIDDEN && deniedAuditor != null) {
                            deniedAuditor.accept(context, path);
                        }
                    } catch (RuntimeException ex) {
                        log.warn("越权审计失败 path={}：{}", path, ex.getMessage());
                    } finally {
                        TenantContextHolder.clear();
                        MDC.remove(RequestContextHolder.MDC_TENANT_ID);
                    }
                });
    }

    private boolean isPublic(String path) {
        if (AuthPaths.isChannelCallback(path)) {
            return true;
        }
        return publicPrefixes.stream().anyMatch(path::startsWith);
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        return problem(exchange, ForgeException.unauthorized(message));
    }

    private Mono<Void> problem(ServerWebExchange exchange, ForgeException exception) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(exception.getStatus());
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        try {
            byte[] body = objectMapper.writeValueAsBytes(ForgeProblems.of(exception,
                    exchange.getRequest().getPath().value(), RequestContextHolder.traceId()));
            DataBuffer buffer = response.bufferFactory().wrap(body);
            return response.writeWith(Mono.just(buffer));
        } catch (Exception ex) {
            response.setStatusCode(HttpStatus.INTERNAL_SERVER_ERROR);
            return response.setComplete();
        }
    }
}
