package com.forge.runtime.report;

import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.config.ReportProperties;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时报表调度器。
 *
 * <p>RLS 约束下运行时不跨租户扫描报表表；调度器只遍历显式配置的租户 ID，
 * 每个租户在独立事务中设置 {@code forge.tenant_id} 后执行。生产多租户环境由外部
 * 调度器按租户调用 {@code POST /internal/v1/reports/schedules:run-due}，不引入 BYPASSRLS。
 */
@Component
public class ReportScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReportScheduler.class);

    private final ReportProperties properties;
    private final ReportScheduleService scheduleService;
    private final ReportExecutionService executionService;

    public ReportScheduler(ReportProperties properties, ReportScheduleService scheduleService,
                           ReportExecutionService executionService) {
        this.properties = properties;
        this.scheduleService = scheduleService;
        this.executionService = executionService;
    }

    @Scheduled(fixedDelayString = "${forge.report.scheduler.tick-ms:30000}", initialDelayString = "15000")
    public void tick() {
        if (!properties.scheduler().enabled()) {
            return;
        }
        for (UUID tenantId : properties.scheduler().tenantIds()) {
            try {
                runTenant(tenantId);
            } catch (RuntimeException ex) {
                log.warn("定时报表调度失败 tenant={}：{}", tenantId, ex.getMessage());
            }
        }
    }

    /** 单个租户的一次调度：先领取到期任务，再处理待执行/待重试的 run。 */
    public int runTenant(UUID tenantId) {
        TenantContext tenant = new TenantContext(tenantId, null, null, Set.of("system"), Set.of(),
                IsolationLevel.L0, null);
        int created = scheduleService.createDueRuns(tenant).size();
        executionService.processDue(tenant);
        return created;
    }
}
