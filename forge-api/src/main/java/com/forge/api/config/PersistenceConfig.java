package com.forge.api.config;

import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import com.forge.common.db.TenantRlsInterceptor;
import com.forge.common.db.UuidTypeHandler;
import java.util.UUID;
import org.apache.ibatis.plugin.Interceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 控制面持久化配置：RLS 拦截器 + UUID 类型映射 + Mapper 扫描。 */
@Configuration
@MapperScan("com.forge.api")
public class PersistenceConfig {

    @Bean
    public Interceptor tenantRlsInterceptor() {
        return new TenantRlsInterceptor();
    }

    @Bean
    public ConfigurationCustomizer uuidTypeHandlerCustomizer() {
        return configuration -> configuration.getTypeHandlerRegistry()
                .register(UUID.class, new UuidTypeHandler());
    }
}
