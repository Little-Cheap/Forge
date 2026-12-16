package com.forge.runtime.report;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.contracts.identity.MemberView;
import com.forge.runtime.audit.AuditActor;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.ticket.TicketMemberClient;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 报表中心接口：模板、参数化查询、分页、CSV 下载、定时任务与执行记录。
 * 查看给主管/坐席/管理员；定时任务管理仅租户管理员。导出与所有写操作写审计。
 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {

    private final ReportService reportService;
    private final ReportScheduleService scheduleService;
    private final ReportExecutionService executionService;
    private final TicketMemberClient memberClient;
    private final AuditClient auditClient;

    public ReportController(ReportService reportService, ReportScheduleService scheduleService,
                            ReportExecutionService executionService,
                            TicketMemberClient memberClient, AuditClient auditClient) {
        this.reportService = reportService;
        this.scheduleService = scheduleService;
        this.executionService = executionService;
        this.memberClient = memberClient;
        this.auditClient = auditClient;
    }

    @GetMapping("/templates")
    public Mono<List<ReportService.TemplateView>> templates(ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireViewer(tenant);
        return Mono.just(reportService.templates());
    }

    @GetMapping("/query")
    public Mono<ReportResult> query(@RequestParam String templateKey,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(required = false) String channel,
                                    @RequestParam(required = false) String status,
                                    @RequestParam(required = false) String priority,
                                    @RequestParam(required = false) String source,
                                    @RequestParam(required = false) String type,
                                    @RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int pageSize,
                                    ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireViewer(tenant);
        ReportFilter filter = ReportFilter.of(from, to, channel, status, priority, source, type);
        return blocking(() -> reportService.query(tenant, templateKey, filter, page, pageSize));
    }

    @GetMapping("/export")
    public Mono<ResponseEntity<byte[]>> export(@RequestParam String templateKey,
                                               @RequestParam(required = false) String from,
                                               @RequestParam(required = false) String to,
                                               @RequestParam(required = false) String channel,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(required = false) String priority,
                                               @RequestParam(required = false) String source,
                                               @RequestParam(required = false) String type,
                                               ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireViewer(actor.tenant());
        ReportFilter filter = ReportFilter.of(from, to, channel, status, priority, source, type);
        return blocking(() -> {
            ReportService.CsvExport csv = reportService.export(actor.tenant(), templateKey, filter);
            auditClient.record(actor, "report.export", "report", templateKey,
                    Map.of("templateKey", templateKey, "from", filter.from() == null ? "default" : filter.from(),
                            "to", filter.to() == null ? "default" : filter.to(),
                            "channel", filter.channel() == null ? "" : filter.channel(),
                            "rowCount", csv.rowCount()));
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
            headers.set(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + csv.filename() + "\"");
            headers.setCacheControl("no-store");
            return ResponseEntity.ok().headers(headers).body(csv.content().getBytes(StandardCharsets.UTF_8));
        });
    }

    @GetMapping("/recipients")
    public Mono<List<MemberView>> recipients(ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireAdmin(tenant);
        return blocking(() -> memberClient.list(tenant));
    }

    @GetMapping("/schedules")
    public Mono<PageResponse<ReportScheduleView>> schedules(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireAdmin(tenant);
        return blocking(() -> scheduleService.list(tenant, page, pageSize));
    }

    @GetMapping("/schedules/{id}")
    public Mono<ReportScheduleView> schedule(@PathVariable String id, ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireAdmin(tenant);
        return blocking(() -> scheduleService.get(tenant, id));
    }

    @PostMapping("/schedules")
    public Mono<ResponseEntity<ReportScheduleView>> create(
            @Valid @RequestBody ReportScheduleRequest request, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireAdmin(actor.tenant());
        return blocking(() -> scheduleService.create(actor.tenant(), actor.tenant().userId(), request))
                .map(view -> {
                    auditClient.record(actor, "report.schedule.create", "report_schedule", view.id(),
                            Map.of("templateKey", view.templateKey(), "frequency", view.frequency(),
                                    "enabled", view.enabled(), "recipients", view.recipients().size()));
                    return ResponseEntity.status(HttpStatus.CREATED).body(view);
                });
    }

    @PutMapping("/schedules/{id}")
    public Mono<ReportScheduleView> update(@PathVariable String id,
                                           @Valid @RequestBody ReportScheduleRequest request,
                                           ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireAdmin(actor.tenant());
        return blocking(() -> scheduleService.update(actor.tenant(), id, request))
                .map(view -> {
                    auditClient.record(actor, "report.schedule.update", "report_schedule", view.id(),
                            Map.of("templateKey", view.templateKey(), "frequency", view.frequency(),
                                    "enabled", view.enabled(), "recipients", view.recipients().size()));
                    return view;
                });
    }

    @DeleteMapping("/schedules/{id}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireAdmin(actor.tenant());
        return blocking(() -> {
            scheduleService.delete(actor.tenant(), id);
            auditClient.record(actor, "report.schedule.delete", "report_schedule", id, Map.of());
            return ResponseEntity.noContent().build();
        });
    }

    @PostMapping("/schedules/{id}:run-now")
    public Mono<ReportRunView> runNow(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireAdmin(actor.tenant());
        return blocking(() -> {
            java.util.UUID runId = scheduleService.createManualRun(actor.tenant(), id);
            auditClient.record(actor, "report.run.trigger", "report_schedule", id,
                    Map.of("runId", runId.toString()));
            return executionService.claimAndExecute(actor.tenant(), runId);
        });
    }

    @GetMapping("/runs")
    public Mono<PageResponse<ReportRunView>> runs(@RequestParam(required = false) String scheduleId,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "20") int pageSize,
                                                  ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireViewer(tenant);
        return blocking(() -> scheduleService.listRuns(tenant, scheduleId, status, page, pageSize));
    }

    @GetMapping("/runs/{id}")
    public Mono<ReportRunView> run(@PathVariable String id, ServerWebExchange exchange) {
        TenantContext tenant = AuditActor.of(exchange).tenant();
        ReportSecurity.requireViewer(tenant);
        return blocking(() -> scheduleService.getRun(tenant, id));
    }

    @PostMapping("/runs/{id}:retry")
    public Mono<ReportRunView> retry(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        ReportSecurity.requireAdmin(actor.tenant());
        return blocking(() -> {
            ReportRunView run = scheduleService.getRun(actor.tenant(), id);
            java.util.UUID runId;
            try {
                runId = java.util.UUID.fromString(run.id());
            } catch (RuntimeException ex) {
                throw ForgeException.notFound(ErrorCodes.REPORT_RUN_NOT_FOUND, "报表执行记录不存在");
            }
            auditClient.record(actor, "report.run.retry", "report_run", run.id(), Map.of());
            return executionService.claimAndExecute(actor.tenant(), runId);
        });
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
