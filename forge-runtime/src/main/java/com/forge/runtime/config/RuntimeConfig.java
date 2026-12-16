package com.forge.runtime.config;

import com.forge.common.config.ForgeProperties;
import com.forge.common.mcp.McpProtocolClient;
import com.forge.common.tenant.DevTenantContextResolver;
import com.forge.common.tenant.TenantContextWebFilter;
import com.forge.common.web.ForgeWebFluxExceptionHandler;
import com.forge.common.web.RequestContextWebFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import javax.sql.DataSource;
import org.apache.ibatis.plugin.Interceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.WebFilter;

/** 运行时 WebFlux、租户与持久化配置。 */
@Configuration
@EnableScheduling
@MapperScan("com.forge.runtime")
@Import(ForgeWebFluxExceptionHandler.class)
public class RuntimeConfig {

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

    @Bean
    public Interceptor tenantRlsInterceptor() {
        return new com.forge.common.db.TenantRlsInterceptor();
    }

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    public TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    @Bean
    public McpProtocolClient mcpProtocolClient(ObjectMapper json, ForgeProperties properties) {
        return new McpProtocolClient(json,
                Duration.ofSeconds(Math.max(1, properties.mcp().connectTimeoutSeconds())));
    }
}
