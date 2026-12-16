package com.forge.runtime.report;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.audit.AuditClient;
import com.forge.runtime.config.ReportProperties;
import com.forge.runtime.db.TenantJdbc;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 定时报表执行器：claim → 生成 → 推送 → 记录状态。失败按配置退避重试；
 * 达到最大次数后保留 failed 状态与错误原因，不伪造成功。
 */
@Service
public class ReportExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ReportExecutionService.class);

    private final TenantJdbc tenantJdbc;
    private final ReportScheduleService scheduleService;
    private final ReportService reportService;
    private final ReportChannelNotifier notifier;
    private final ReportProperties properties;
    private final AuditClient auditClient;
    private final ObjectMapper objectMapper;

    public ReportExecutionService(TenantJdbc tenantJdbc, ReportScheduleService scheduleService,
                                  ReportService reportService, ReportChannelNotifier notifier,
                                  ReportProperties properties, AuditClient auditClient,
                                  ObjectMapper objectMapper) {
        this.tenantJdbc = tenantJdbc;
        this.scheduleService = scheduleService;
        this.reportService = reportService;
        this.notifier = notifier;
        this.properties = properties;
        this.auditClient = auditClient;
        this.objectMapper = objectMapper;
    }

    public ReportRunView claimAndExecute(TenantContext tenant, UUID runId) {
        ClaimedRow row = claim(tenant, runId);
        if (row == null) {
            return scheduleService.requireRun(tenant, runId);
        }
        try {
            execute(tenant, row);
            markSucceeded(tenant, row);
        } catch (RuntimeException ex) {
            String error = ex instanceof ForgeException forge ? forge.getMessage() : ex.getMessage();
            markFailed(tenant, row, error == null ? ex.getClass().getSimpleName() : error);
            log.warn("定时报表执行失败 tenant={} run={} attempt={}：{}", tenant.tenantId(), runId,
                    row.attempt(), error);
        }
        return scheduleService.requireRun(tenant, runId);
    }

    public void processDue(TenantContext tenant) {
        for (UUID runId : scheduleService.dueRunIds(tenant)) {
            claimAndExecute(tenant, runId);
        }
    }

    private ClaimedRow claim(TenantContext tenant, UUID runId) {
        return tenantJdbc.write(tenant, jdbc -> {
            List<ClaimedRow> rows = jdbc.query("""
                            UPDATE rt.report_run
                               SET status = 'running', attempt = attempt + 1,
                                   started_at = now(), next_retry_at = NULL
                             WHERE tenant_id = ? AND id = ? AND attempt < max_attempts
                               AND (status IN ('pending','failed')
                                    OR (status = 'running'
                                        AND started_at < now() - interval '10 minutes'))
                            RETURNING id, schedule_id, template_key, params::text AS params,
                                      period_start, period_end, attempt, max_attempts
                            """,
                    (rs, rowNum) -> new ClaimedRow(
                            rs.getObject("id", UUID.class),
                            rs.getObject("schedule_id", UUID.class),
                            rs.getString("template_key"),
                            readMap(rs.getString("params")),
                            rs.getObject("period_start", OffsetDateTime.class),
                            rs.getObject("period_end", OffsetDateTime.class),
                            rs.getInt("attempt"),
                            rs.getInt("max_attempts")),
                    tenant.tenantId(), runId);
            return rows.isEmpty() ? null : rows.get(0);
        });
    }

    private void execute(TenantContext tenant, ClaimedRow row) {
        ReportTemplate template = ReportTemplate.fromKey(row.templateKey());
        if (template == null) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_TEMPLATE_NOT_FOUND,
                    "未知报表模板：" + row.templateKey());
        }
        ScheduleInfo schedule = loadSchedule(tenant, row.scheduleId());
        ZoneId zone = ZoneId.of(schedule.timezone());
        LocalDate from = row.periodStart().atZoneSameInstant(zone).toLocalDate();
        LocalDate to = row.periodEnd().atZoneSameInstant(zone).toLocalDate();
        ReportFilter filter = ReportFilter.of(from.toString(), to.toString(),
                row.params().get("channel"), row.params().get("status"),
                row.params().get("priority"), row.params().get("source"),
                row.params().get("type"));
        ReportRange range = new ReportRange(from, to, zone);
        ReportResult result = reportService.queryAll(tenant, template, range, filter);
        String title = "【Forge 报表】" + schedule.name() + "（" + from + " ~ " + to + "）";
        String summary = ReportSummaryBuilder.build(title, result, properties.consoleBaseUrl());
        ReportChannelNotifier.SendResult send = notifier.send(tenant,
                "report:" + row.id(), title, summary, schedule.recipients());
        if (!send.sent()) {
            throw new ForgeException(ErrorCodes.REPORT_SEND_FAILED, org.springframework.http.HttpStatus.BAD_GATEWAY,
                    send.reason() == null ? "飞书发送失败" : send.reason());
        }
        updateSummary(tenant, row.id(), Map.of("title", title, "accepted", send.accepted(),
                "rowCount", result.total(), "summary", summary));
    }

    private ScheduleInfo loadSchedule(TenantContext tenant, UUID scheduleId) {
        if (scheduleId == null) {
            throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
        }
        return tenantJdbc.read(tenant, jdbc -> {
            List<ScheduleInfo> rows = jdbc.query("""
                            SELECT name, timezone, recipients::text AS recipients
                              FROM rt.report_schedule
                             WHERE tenant_id = ? AND id = ?
                            """,
                    (rs, rowNum) -> new ScheduleInfo(rs.getString("name"),
                            rs.getString("timezone"), readRecipients(rs.getString("recipients"))),
                    tenant.tenantId(), scheduleId);
            if (rows.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
            }
            return rows.get(0);
        });
    }

    private void updateSummary(TenantContext tenant, UUID runId, Map<String, Object> summary) {
        tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.report_run SET summary = ?::jsonb WHERE tenant_id = ? AND id = ?
                """, writeJson(summary), tenant.tenantId(), runId));
    }

    private void markSucceeded(TenantContext tenant, ClaimedRow row) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.report_run
                       SET status = 'succeeded', finished_at = now(), error = NULL,
                           row_count = COALESCE((summary->>'rowCount')::int, row_count)
                     WHERE tenant_id = ? AND id = ?
                    """, tenant.tenantId(), row.id());
            if (row.scheduleId() != null) {
                jdbc.update("""
                        UPDATE rt.report_schedule
                           SET last_status = 'succeeded', last_error = NULL, updated_at = now()
                         WHERE tenant_id = ? AND id = ?
                        """, tenant.tenantId(), row.scheduleId());
            }
            return null;
        });
        auditClient.recordSystem(tenant, "report.run.succeeded", "report_run", row.id().toString(),
                "success", null, Map.of("template", row.templateKey(), "attempt", row.attempt()));
    }

    private void markFailed(TenantContext tenant, ClaimedRow row, String error) {
        int attempt = row.attempt();
        boolean retry = attempt < row.maxAttempts();
        long backoff = retry ? backoffSeconds(attempt) : 0;
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.report_run
                       SET status = 'failed', error = ?, finished_at = now(),
                           next_retry_at = CASE WHEN ?::boolean
                               THEN now() + make_interval(secs => ?) ELSE NULL END
                     WHERE tenant_id = ? AND id = ?
                    """, truncate(error), retry, backoff, tenant.tenantId(), row.id());
            if (row.scheduleId() != null) {
                jdbc.update("""
                        UPDATE rt.report_schedule
                           SET last_status = 'failed', last_error = ?, updated_at = now()
                         WHERE tenant_id = ? AND id = ?
                        """, truncate(error), tenant.tenantId(), row.scheduleId());
            }
            return null;
        });
        auditClient.recordSystem(tenant, "report.run.failed", "report_run", row.id().toString(),
                "error", truncate(error), Map.of("template", row.templateKey(), "attempt", attempt,
                        "retry", retry));
    }

    private long backoffSeconds(int attempt) {
        List<Integer> backoffs = properties.scheduler().retryBackoffSeconds();
        if (backoffs == null || backoffs.isEmpty()) {
            return 60;
        }
        int index = Math.min(Math.max(attempt - 1, 0), backoffs.size() - 1);
        return backoffs.get(index);
    }

    private List<ReportRecipient> readRecipients(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<ReportRecipient>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, String> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> raw = objectMapper.readValue(json, new TypeReference<>() {
            });
            Map<String, String> values = new LinkedHashMap<>();
            raw.forEach((key, value) -> {
                if (value != null) {
                    values.put(key, String.valueOf(value));
                }
            });
            return values;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "报表摘要序列化失败", ex);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return "未知错误";
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private record ClaimedRow(UUID id, UUID scheduleId, String templateKey, Map<String, String> params,
                              OffsetDateTime periodStart, OffsetDateTime periodEnd, int attempt,
                              int maxAttempts) {
    }

    private record ScheduleInfo(String name, String timezone, List<ReportRecipient> recipients) {
    }
}
