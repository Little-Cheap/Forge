package com.forge.common.db;

import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * JdbcTemplate 场景下的事务级租户设置。
 *
 * <p>MyBatis 语句由 {@link TenantRlsInterceptor} 自动处理；直接使用 JdbcTemplate 的服务
 * （例如审计哈希链）必须在事务开始后显式调用本方法，否则 RLS 会因取不到租户而拒绝操作。
 */
public final class TenantRlsSupport {

    private TenantRlsSupport() {
    }

    public static void apply(JdbcTemplate jdbcTemplate) {
        TenantContext context = TenantContextHolder.require();
        jdbcTemplate.queryForObject("select set_config('forge.tenant_id', ?, true)",
                String.class, context.tenantId().toString());
    }
}
