package com.forge.channel.config;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.DevTenantContextResolver;
import com.forge.common.tenant.TenantContextWebFilter;
import com.forge.common.web.ForgeWebFluxExceptionHandler;
import com.forge.common.web.RequestContextWebFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.web.server.WebFilter;

/** 渠道网关 WebFlux 配置。渠道回调在 M6 增加验签 WebFilter。 */
@Configuration
@Import(ForgeWebFluxExceptionHandler.class)
public class ChannelGatewayConfig {

    @Bean
    @Order(-200)
    public WebFilter requestContextWebFilter() {
        return new RequestContextWebFilter();
    }

    @Bean
    @Order(-190)
    public WebFilter tenantContextWebFilter(ForgeProperties properties) {
        boolean devMode = properties.auth().mode() == ForgeProperties.Auth.Mode.dev;
        return new TenantContextWebFilter(new DevTenantContextResolver(properties), devMode);
    }
}
