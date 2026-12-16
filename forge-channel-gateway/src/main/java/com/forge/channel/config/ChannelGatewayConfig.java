package com.forge.channel.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.common.auth.SessionAuthWebFilter;
import com.forge.common.auth.SessionTokenService;
import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.common.web.ForgeWebFluxExceptionHandler;
import com.forge.common.web.RequestContextWebFilter;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.web.server.WebFilter;

/**
 * 渠道网关 WebFlux 配置。
 *
 * <p>控制台接口走统一会话鉴权；/channels/** 回调由渠道验签逻辑处理，/internal/** 走内部令牌。
 */
@Configuration
@Import(ForgeWebFluxExceptionHandler.class)
public class ChannelGatewayConfig {

    @Bean
    @Order(-200)
    public WebFilter requestContextWebFilter() {
        return new RequestContextWebFilter();
    }

    @Bean
    public SessionTokenService sessionTokenService(ForgeProperties properties) {
        return new SessionTokenService(properties.auth().sessionSigningKey(),
                properties.auth().sessionIssuer(), properties.auth().sessionAudience(),
                properties.auth().sessionTtlMinutes());
    }

    @Bean
    @Order(-190)
    public WebFilter sessionAuthWebFilter(ObjectMapper objectMapper, SessionTokenService tokenService,
                                          ChannelAuditClient auditClient) {
        return new SessionAuthWebFilter(tokenService, objectMapper, Set.of("/internal/"),
                (TenantContext context, String path) -> auditClient.record(context,
                        context.userId() == null ? null : context.userId().toString(),
                        "authz.denied", "request", path, "denied", "FORBIDDEN", Map.of("path", path)));
    }
}
