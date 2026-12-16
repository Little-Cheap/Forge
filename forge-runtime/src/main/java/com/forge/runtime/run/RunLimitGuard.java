package com.forge.runtime.run;

import com.forge.common.error.ForgeException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 租户级运行并发限制。P4 单实例进程内计数，保证不会因为队列堆积拖垮运行时；
 * 多副本部署时需替换为 Redis 令牌桶（见 03 文档 8.1 公平性）。
 */
@Component
public class RunLimitGuard {

    private final ConcurrentHashMap<UUID, AtomicInteger> active = new ConcurrentHashMap<>();
    private final RunProperties properties;

    public RunLimitGuard(RunProperties properties) {
        this.properties = properties;
    }

    public void acquire(UUID tenantId) {
        AtomicInteger counter = active.computeIfAbsent(tenantId, key -> new AtomicInteger());
        int current = counter.incrementAndGet();
        if (current > properties.maxConcurrentPerTenant()) {
            counter.decrementAndGet();
            throw new ForgeException("RUN_CONCURRENCY_QUOTA_EXCEEDED", HttpStatus.TOO_MANY_REQUESTS,
                    "租户并发运行已达上限（" + properties.maxConcurrentPerTenant() + "），请稍后重试");
        }
    }

    public void release(UUID tenantId) {
        AtomicInteger counter = active.get(tenantId);
        if (counter != null) {
            counter.updateAndGet(value -> Math.max(0, value - 1));
        }
    }

    public int active(UUID tenantId) {
        AtomicInteger counter = active.get(tenantId);
        return counter == null ? 0 : counter.get();
    }
}
