package com.forge.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.auth.SessionAuthServletFilter;
import com.forge.common.auth.SessionTokenService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import com.forge.common.web.RequestContextServletFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层：请求关联 ID、会话鉴权、内部接口令牌校验。
 *
 * <p>用户请求只认 HttpOnly 会话 Cookie；X-Forge-* 身份头仅在 /internal/** 下由内部令牌
 * 校验后使用，服务账号与内部调用链保持独立。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    public static final String INTERNAL_TOKEN_HEADER = "X-Forge-Internal-Token";
    public static final String INTERNAL_TENANT_HEADER = "X-Forge-Tenant";
    public static final String INTERNAL_USER_HEADER = "X-Forge-User";
    public static final String INTERNAL_ROLES_HEADER = "X-Forge-Roles";

    private final ForgeProperties properties;

    public WebConfig(ForgeProperties properties) {
        this.properties = properties;
    }

    @Bean
    public SessionTokenService sessionTokenService() {
        return new SessionTokenService(properties.auth().sessionSigningKey(),
                properties.auth().sessionIssuer(), properties.auth().sessionAudience(),
                properties.auth().sessionTtlMinutes());
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public FilterRegistrationBean<RequestContextServletFilter> forgeRequestContextFilter() {
        FilterRegistrationBean<RequestContextServletFilter> registration =
                new FilterRegistrationBean<>(new RequestContextServletFilter());
        registration.setOrder(-200);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public FilterRegistrationBean<SessionAuthServletFilter> forgeSessionAuthFilter(
            SessionTokenService tokenService, ObjectMapper objectMapper,
            com.forge.api.auth.AuthSessionRepository sessionRepository,
            com.forge.api.auth.AuthAuditService authAuditService) {
        SessionAuthServletFilter filter = new SessionAuthServletFilter(tokenService, objectMapper,
                principal -> {
                    if (principal.sessionId() == null) {
                        return false;
                    }
                    try {
                        return sessionRepository.isActive(principal.tenantId(),
                                UUID.fromString(principal.sessionId()), principal.userId());
                    } catch (IllegalArgumentException ex) {
                        return false;
                    }
                },
                (context, path) -> authAuditService.denied(context, path, "CSRF_FAILED"));
        FilterRegistrationBean<SessionAuthServletFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setOrder(-185);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public HandlerInterceptor internalTokenInterceptor() {
        String expectedToken = properties.internal().token();
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                String token = request.getHeader(INTERNAL_TOKEN_HEADER);
                if (token == null || !MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
                        token.getBytes(StandardCharsets.UTF_8))) {
                    throw ForgeException.unauthorized("内部接口令牌缺失或不匹配");
                }
                if (request.getHeader(INTERNAL_TENANT_HEADER) == null) {
                    throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                            "内部调用必须显式携带 " + INTERNAL_TENANT_HEADER);
                }
                // 内部调用不依赖用户会话：令牌校验通过后由显式租户头建立上下文，
                // 仍受 RLS 约束；仅此路径信任 X-Forge-* 头。
                UUID tenantId;
                try {
                    tenantId = UUID.fromString(request.getHeader(INTERNAL_TENANT_HEADER));
                } catch (RuntimeException ex) {
                    throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                            INTERNAL_TENANT_HEADER + " 必须是合法 UUID");
                }
                String userHeader = request.getHeader(INTERNAL_USER_HEADER);
                UUID userId = null;
                if (userHeader != null && !userHeader.isBlank()) {
                    try {
                        userId = UUID.fromString(userHeader);
                    } catch (RuntimeException ex) {
                        throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                                INTERNAL_USER_HEADER + " 必须是合法 UUID");
                    }
                }
                String rolesHeader = request.getHeader(INTERNAL_ROLES_HEADER);
                Set<String> roles = rolesHeader == null || rolesHeader.isBlank() ? Set.of()
                        : Arrays.stream(rolesHeader.split(",")).map(String::trim)
                                .filter(role -> !role.isEmpty())
                                .collect(Collectors.toCollection(LinkedHashSet::new));
                TenantContext context = new TenantContext(tenantId, userId, null, roles, Set.of(),
                        IsolationLevel.L0, RequestContextHolder.traceId());
                TenantContextHolder.set(context);
                request.setAttribute(TenantContext.class.getName(), context);
                return true;
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                        Object handler, Exception ex) {
                TenantContextHolder.clear();
            }
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(internalTokenInterceptor()).addPathPatterns("/internal/**");
    }
}
