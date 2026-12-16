package com.forge.runtime.report;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 内部调度入口：外部调度器（K8s CronJob / 平台任务）按租户触发一次到期的定时报表。
 *
 * <p>必须显式携带租户头，运行器在该租户的 RLS 上下文内执行；不提供跨租户扫描接口。
 */
@RestController
@RequestMapping("/internal/v1/reports")
public class InternalReportSchedulerController {

    private final ReportScheduler scheduler;
    private final ForgeProperties properties;

    public InternalReportSchedulerController(ReportScheduler scheduler, ForgeProperties properties) {
        this.scheduler = scheduler;
        this.properties = properties;
    }

    @PostMapping("/schedules:run-due")
    public Mono<ResponseEntity<Map<String, Object>>> runDue(
            @RequestHeader("X-Forge-Internal-Token") String token,
            @RequestHeader("X-Forge-Tenant") UUID tenantId) {
        if (!properties.internal().token().equals(token)) {
            return Mono.error(ForgeException.unauthorized("内部接口令牌缺失或不匹配"));
        }
        return blocking(() -> {
            int created = scheduler.runTenant(tenantId);
            return ResponseEntity.accepted().body(Map.of("created", created));
        });
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
