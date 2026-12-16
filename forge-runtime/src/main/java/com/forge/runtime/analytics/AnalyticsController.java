package com.forge.runtime.analytics;

import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.config.ReportProperties;
import com.forge.runtime.report.ReportSecurity;
import java.util.function.Supplier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 质量看板接口。指标口径固定在服务端，前端只能传时间范围与渠道；
 * 权限：主管/坐席/管理员，普通成员 403。
 */
@RestController
@RequestMapping("/api/v1/analytics")
public class AnalyticsController {

    private final AnalyticsService analyticsService;
    private final ReportProperties properties;

    public AnalyticsController(AnalyticsService analyticsService, ReportProperties properties) {
        this.analyticsService = analyticsService;
        this.properties = properties;
    }

    @GetMapping("/quality")
    public Mono<QualityMetrics> quality(@RequestParam(required = false) String from,
                                        @RequestParam(required = false) String to,
                                        @RequestParam(required = false) String channel,
                                        ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireViewer(actor.tenant());
        return blocking(() -> analyticsService.quality(actor.tenant(), from, to, channel,
                properties.timezone(), properties.defaultDays(), properties.maxDays()));
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
