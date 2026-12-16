package com.forge.channel.db;

import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 事务化的租户 JdbcTemplate。与运行时同一口径：事务内设置 forge.tenant_id，
 * 所有 ch schema 表启用 FORCE ROW LEVEL SECURITY，取不到租户直接失败。
 */
@Component
public class ChannelJdbc {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public ChannelJdbc(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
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
        if (context == null || context.tenantId() == null) {
            throw new TenantContextHolder.TenantContextMissingException();
        }
        TenantContext previous = TenantContextHolder.current();
        TenantContextHolder.set(context);
        try {
            return transactionTemplate.execute(status -> {
                jdbcTemplate.queryForObject("select set_config('forge.tenant_id', ?, true)",
                        String.class, context.tenantId().toString());
                return work.apply(jdbcTemplate);
            });
        } finally {
            if (previous == null) {
                TenantContextHolder.clear();
            } else {
                TenantContextHolder.set(previous);
            }
        }
    }
}
