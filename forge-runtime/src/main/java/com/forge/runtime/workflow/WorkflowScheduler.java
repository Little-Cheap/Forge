package com.forge.runtime.workflow;

import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 工作流定时触发器调度：复用现有报表调度器的租户轮询模式，
 * 每个租户在 RLS 上下文中向 forge-api 领取到期 schedule 触发器并幂等创建 Run。
 */
@Component
public class WorkflowScheduler {

    private static final Logger log = LoggerFactory.getLogger(WorkflowScheduler.class);

    private final WorkflowProperties properties;
    private final WorkflowRunService runService;

    public WorkflowScheduler(WorkflowProperties properties, WorkflowRunService runService) {
        this.properties = properties;
        this.runService = runService;
    }

    @Scheduled(fixedDelayString = "${forge.workflow.scheduler.tick-ms:30000}",
            initialDelayString = "${forge.workflow.scheduler.initial-delay-ms:15000}")
    public void tick() {
        if (!properties.scheduler().enabled()) {
            return;
        }
        for (UUID tenantId : properties.scheduler().tenantIds()) {
            try {
                int created = runTenant(tenantId);
                if (created > 0) {
                    log.info("工作流定时调度 tenant={} created={}", tenantId, created);
                }
            } catch (RuntimeException ex) {
                log.warn("工作流定时调度失败 tenant={}：{}", tenantId, ex.getMessage());
            }
        }
    }

    public int runTenant(UUID tenantId) {
        TenantContext tenant = new TenantContext(tenantId, null, null, Set.of("system"), Set.of(),
                IsolationLevel.L0, null);
        List<?> results = runService.runDueSchedules(tenant);
        return results.size();
    }
}
