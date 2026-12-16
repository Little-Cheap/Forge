package com.forge.runtime.db;

import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 事务化的租户 JdbcTemplate。
 *
 * <p>WebFlux 的请求线程与阻塞 JDBC 线程不同，ThreadLocal 租户上下文不会自动传递；
 * 这里显式设置上下文并在同一事务内执行 {@code set_config('forge.tenant_id', ..., true)}，
 * 保证 RLS 始终生效。任何绕过本类直接使用 JdbcTemplate 的租户数据访问都会被 RLS 拒绝。
 */
@Component
public class TenantJdbc {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public TenantJdbc(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    public <T> T read(TenantContext context, Function<JdbcTemplate, T> work) {
        return execute(context, work);
    }

    public <T> T write(TenantContext context, Function<JdbcTemplate, T> work) {
        return execute(context, work);
    }

    private <T> T execute(TenantContext context, Function<JdbcTemplate, T> work) {
        TenantContext previous = TenantContextHolder.current();
        TenantContextHolder.set(context);
        try {
            T result = transactionTemplate.execute(status -> {
                jdbcTemplate.queryForObject("select set_config('forge.tenant_id', ?, true)",
                        String.class, context.tenantId().toString());
                return work.apply(jdbcTemplate);
            });
            return result;
        } finally {
            if (previous == null) {
                TenantContextHolder.clear();
            } else {
                TenantContextHolder.set(previous);
            }
        }
    }
}
