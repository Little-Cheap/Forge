package com.forge.common.db;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 在事务内把租户写入 PostgreSQL 会话变量，供 RLS 策略读取。
 *
 * <p>约束：
 * <ul>
 *   <li>只使用事务级 set_config(..., true)，提交/回滚后自动失效，不会污染连接池；</li>
 *   <li>每个事务每个连接只设置一次，避免每条 SQL 多一次往返；</li>
 *   <li>无租户上下文或无事务时直接失败关闭，禁止返回未过滤的数据。</li>
 * </ul>
 */
@Intercepts({
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
                        org.apache.ibatis.cache.CacheKey.class, BoundSql.class}),
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class TenantRlsInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(TenantRlsInterceptor.class);
    private static final String SET_TENANT_SQL = "select set_config('forge.tenant_id', ?, true)";
    private static final ThreadLocal<Set<Connection>> INITIALIZED =
            ThreadLocal.withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        TenantContext context = TenantContextHolder.require();
        Executor executor = (Executor) invocation.getTarget();

        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new ForgeException(ErrorCodes.RLS_TRANSACTION_REQUIRED, HttpStatus.INTERNAL_SERVER_ERROR,
                    "租户数据访问必须在事务中执行");
        }

        Connection connection = executor.getTransaction().getConnection();
        if (INITIALIZED.get().add(connection)) {
            applyTenant(connection, context);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    INITIALIZED.remove();
                }
            });
        }
        return invocation.proceed();
    }

    private void applyTenant(Connection connection, TenantContext context) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SET_TENANT_SQL)) {
            statement.setString(1, context.tenantId().toString());
            statement.execute();
        }
        if (log.isDebugEnabled()) {
            log.debug("已为当前事务设置租户上下文 tenantId={}", context.tenantId());
        }
    }
}
