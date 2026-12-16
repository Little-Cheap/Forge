package com.forge.api.config;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.DevTenantContextResolver;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.tenant.TenantContextServletFilter;
import com.forge.common.web.RequestContextHolder;
import com.forge.common.web.RequestContextServletFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Web 层：请求关联 ID、租户上下文、内部接口令牌校验。 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    public static final String INTERNAL_TOKEN_HEADER = "X-Forge-Internal-Token";

    private final ForgeProperties properties;

    public WebConfig(ForgeProperties properties) {
        this.properties = properties;
    }

    @Bean
    public DevTenantContextResolver devTenantContextResolver() {
        return new DevTenantContextResolver(properties);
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
    public FilterRegistrationBean<TenantContextServletFilter> forgeTenantContextFilter(
            DevTenantContextResolver resolver) {
        boolean devMode = properties.auth().mode() == ForgeProperties.Auth.Mode.dev;
        FilterRegistrationBean<TenantContextServletFilter> registration =
                new FilterRegistrationBean<>(new TenantContextServletFilter(resolver, devMode));
        registration.setOrder(-190);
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
                if (token == null || !expectedToken.equals(token)) {
                    throw ForgeException.unauthorized("内部接口令牌缺失或不匹配");
                }
                if (request.getHeader(DevTenantContextResolver.TENANT_HEADER) == null) {
                    throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                            "内部调用必须显式携带 " + DevTenantContextResolver.TENANT_HEADER);
                }
                // 内部调用不依赖前端 JWT：令牌校验通过后由显式租户头建立上下文，
                // 仍受 RLS 约束；生产模式下也能工作。
                UUID tenantId;
                try {
                    tenantId = UUID.fromString(request.getHeader(DevTenantContextResolver.TENANT_HEADER));
                } catch (RuntimeException ex) {
                    throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                            DevTenantContextResolver.TENANT_HEADER + " 必须是合法 UUID");
                }
                String userHeader = request.getHeader(DevTenantContextResolver.USER_HEADER);
                UUID userId = userHeader == null || userHeader.isBlank() ? null : UUID.fromString(userHeader);
                String rolesHeader = request.getHeader(DevTenantContextResolver.ROLES_HEADER);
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
