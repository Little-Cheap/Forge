package com.forge.common.tenant;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import reactor.util.context.Context;

/**
 * 租户上下文持有者：HTTP 线程用 ThreadLocal，Reactor 链路同时写入 Context。
 *
 * <p>失败关闭：取不到租户时抛异常，禁止降级为「查全表」。
 */
public final class TenantContextHolder {

    private static final ThreadLocal<TenantContext> CURRENT = new ThreadLocal<>();

    private TenantContextHolder() {
    }

    public static void set(TenantContext context) {
        CURRENT.set(context);
    }

    public static TenantContext current() {
        return CURRENT.get();
    }

    public static boolean isPresent() {
        return CURRENT.get() != null;
    }

    public static TenantContext require() {
        TenantContext context = CURRENT.get();
        if (context == null || context.tenantId() == null) {
            throw new TenantContextMissingException();
        }
        return context;
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static Runnable wrap(Runnable task) {
        TenantContext context = current();
        return () -> {
            TenantContext previous = current();
            set(context);
            try {
                task.run();
            } finally {
                if (previous == null) {
                    clear();
                } else {
                    set(previous);
                }
            }
        };
    }

    public static <T> Supplier<T> wrap(Supplier<T> task) {
        TenantContext context = current();
        return () -> {
            TenantContext previous = current();
            set(context);
            try {
                return task.get();
            } finally {
                if (previous == null) {
                    clear();
                } else {
                    set(previous);
                }
            }
        };
    }

    public static Context writeTo(Context reactorContext, TenantContext context) {
        return reactorContext.put(TenantContext.class, context);
    }

    public static reactor.core.publisher.Mono<TenantContext> fromReactor() {
        return reactor.core.publisher.Mono.deferContextual(
                view -> reactor.core.publisher.Mono.justOrEmpty(view.getOrEmpty(TenantContext.class)));
    }

    /** 租户缺失属于配置/调用错误，返回 500 并告警，绝不返回空结果集。 */
    public static class TenantContextMissingException extends ForgeException {
        public TenantContextMissingException() {
            super(ErrorCodes.TENANT_CONTEXT_MISSING, HttpStatus.INTERNAL_SERVER_ERROR,
                    "缺少租户上下文，请求已拒绝");
        }
    }
}
