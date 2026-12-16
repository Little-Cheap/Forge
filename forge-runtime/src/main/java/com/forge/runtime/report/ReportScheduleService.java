package com.forge.runtime.report;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.common.PageResponse;
import com.forge.runtime.config.ReportProperties;
import com.forge.runtime.db.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 定时报表配置与执行记录。租户可配置模板、频率、筛选与接收人；
 * 写操作全部走 RLS 事务，审计由控制器在成功后写入。
 */
@Service
public class ReportScheduleService {

    private static final String COLUMNS = """
            id, name, template_key, params::text AS params, frequency, day_of_week, hour_of_day,
            timezone, recipients::text AS recipients, enabled, next_run_at, last_run_at,
            last_status, last_error, created_by, created_at, updated_at
            """;

    private final TenantJdbc tenantJdbc;
    private final ReportService reportService;
    private final ReportProperties properties;
    private final ObjectMapper objectMapper;

    public ReportScheduleService(TenantJdbc tenantJdbc, ReportService reportService,
                                 ReportProperties properties, ObjectMapper objectMapper) {
        this.tenantJdbc = tenantJdbc;
        this.reportService = reportService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public PageResponse<ReportScheduleView> list(TenantContext tenant, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        long offset = (long) (safePage - 1) * safeSize;
        List<ReportScheduleView> items = tenantJdbc.read(tenant, jdbc -> jdbc.query(
                "SELECT " + COLUMNS + " FROM rt.report_schedule"
                        + " WHERE tenant_id = ? AND deleted_at IS NULL"
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> toView(rs), tenant.tenantId(), safeSize, offset));
        Long total = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM rt.report_schedule WHERE tenant_id = ? AND deleted_at IS NULL",
                Long.class, tenant.tenantId()));
        return new PageResponse<>(items, null, total == null ? 0 : total);
    }

    public ReportScheduleView get(TenantContext tenant, String idValue) {
        UUID id = parseId(idValue);
        return require(tenant, id);
    }

    public ReportScheduleView create(TenantContext tenant, UUID createdBy,
                                     ReportScheduleRequest request) {
        Normalized normalized = normalize(request);
        UUID id = Uuid7.generate();
        Instant nextRunAt = ReportPeriods.nextRun(normalized.frequency(), normalized.dayOfWeek(),
                normalized.hourOfDay(), normalized.timezone(), Instant.now());
        try {
            tenantJdbc.write(tenant, jdbc -> {
                jdbc.update("""
                        INSERT INTO rt.report_schedule
                            (id, tenant_id, name, template_key, params, frequency, day_of_week,
                             hour_of_day, timezone, recipients, enabled, next_run_at, created_by,
                             created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, now(), now())
                        """, id, tenant.tenantId(), normalized.name(), normalized.template().key(),
                        writeJson(normalized.params()), normalized.frequency(),
                        normalized.dayOfWeek(), normalized.hourOfDay(), normalized.timezone(),
                        writeJson(normalized.recipients()), normalized.enabled(),
                        timestamp(nextRunAt), createdBy);
                return null;
            });
        } catch (DuplicateKeyException ex) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_SCHEDULE_NAME_EXISTS,
                    "同名定时报表已存在：" + normalized.name());
        }
        return require(tenant, id);
    }

    public ReportScheduleView update(TenantContext tenant, String idValue,
                                     ReportScheduleRequest request) {
        UUID id = parseId(idValue);
        require(tenant, id);
        Normalized normalized = normalize(request);
        Instant nextRunAt = ReportPeriods.nextRun(normalized.frequency(), normalized.dayOfWeek(),
                normalized.hourOfDay(), normalized.timezone(), Instant.now());
        try {
            tenantJdbc.write(tenant, jdbc -> {
                int updated = jdbc.update("""
                        UPDATE rt.report_schedule
                           SET name = ?, template_key = ?, params = ?::jsonb, frequency = ?,
                               day_of_week = ?, hour_of_day = ?, timezone = ?, recipients = ?::jsonb,
                               enabled = ?, next_run_at = ?, updated_at = now()
                         WHERE tenant_id = ? AND id = ? AND deleted_at IS NULL
                        """, normalized.name(), normalized.template().key(),
                        writeJson(normalized.params()), normalized.frequency(), normalized.dayOfWeek(),
                        normalized.hourOfDay(), normalized.timezone(),
                        writeJson(normalized.recipients()), normalized.enabled(),
                        timestamp(nextRunAt), tenant.tenantId(), id);
                if (updated == 0) {
                    throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
                }
                return null;
            });
        } catch (DuplicateKeyException ex) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_SCHEDULE_NAME_EXISTS,
                    "同名定时报表已存在：" + normalized.name());
        }
        return require(tenant, id);
    }

    public void delete(TenantContext tenant, String idValue) {
        UUID id = parseId(idValue);
        int updated = tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.report_schedule
                   SET deleted_at = now(), enabled = false, updated_at = now()
                 WHERE tenant_id = ? AND id = ? AND deleted_at IS NULL
                """, tenant.tenantId(), id));
        if (updated == 0) {
            throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
        }
    }

    /** 立即生成一次：按当前周期创建 run，再由执行器同步生成并发送。 */
    public UUID createManualRun(TenantContext tenant, String idValue) {
        ScheduleRow row = requireRow(tenant, parseId(idValue));
        return createRun(tenant, row, Instant.now());
    }

    public PageResponse<ReportRunView> listRuns(TenantContext tenant, String scheduleId,
                                                String status, int page, int pageSize) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        long offset = (long) (safePage - 1) * safeSize;
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        if (scheduleId != null && !scheduleId.isBlank()) {
            where.append(" AND schedule_id = ?");
            params.add(parseId(scheduleId));
        }
        if (status != null && !status.isBlank()) {
            if (!List.of("pending", "running", "succeeded", "failed").contains(status)) {
                throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                        "未知执行状态：" + status);
            }
            where.append(" AND status = ?");
            params.add(status);
        }
        List<ReportRunView> items = tenantJdbc.read(tenant, jdbc -> jdbc.query(
                "SELECT id, schedule_id, template_key, params::text AS params, period_start,"
                        + " period_end, status, attempt, max_attempts, next_retry_at, row_count,"
                        + " summary::text AS summary, error, started_at, finished_at, created_at"
                        + " FROM rt.report_run" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> toRunView(rs),
                append(params, safeSize, offset)));
        Long total = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM rt.report_run" + where, Long.class, params.toArray()));
        return new PageResponse<>(items, null, total == null ? 0 : total);
    }

    public ReportRunView getRun(TenantContext tenant, String idValue) {
        UUID id = parseId(idValue);
        return requireRun(tenant, id);
    }

    public ReportRunView requireRun(TenantContext tenant, UUID id) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<ReportRunView> rows = jdbc.query(
                    "SELECT id, schedule_id, template_key, params::text AS params, period_start,"
                            + " period_end, status, attempt, max_attempts, next_retry_at, row_count,"
                            + " summary::text AS summary, error, started_at, finished_at, created_at"
                            + " FROM rt.report_run WHERE tenant_id = ? AND id = ?",
                    (rs, rowNum) -> toRunView(rs), tenant.tenantId(), id);
            if (rows.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.REPORT_RUN_NOT_FOUND, "报表执行记录不存在");
            }
            return rows.get(0);
        });
    }

    /** 调度器入口：领取到期的定时任务并创建 run，返回新建 run ID。 */
    public List<UUID> createDueRuns(TenantContext tenant) {
        Instant now = Instant.now();
        return tenantJdbc.write(tenant, jdbc -> {
            List<ScheduleRow> due = jdbc.query(
                    "SELECT " + COLUMNS + " FROM rt.report_schedule"
                            + " WHERE tenant_id = ? AND enabled AND deleted_at IS NULL"
                            + " AND next_run_at <= now()"
                            + " ORDER BY next_run_at LIMIT 20 FOR UPDATE SKIP LOCKED",
                    (rs, rowNum) -> toRow(rs), tenant.tenantId());
            List<UUID> runIds = new ArrayList<>();
            for (ScheduleRow row : due) {
                Instant next = ReportPeriods.nextRun(row.frequency(), row.dayOfWeek(),
                        row.hourOfDay(), row.timezone(), now);
                jdbc.update("""
                        UPDATE rt.report_schedule
                           SET last_run_at = now(), next_run_at = ?, updated_at = now()
                         WHERE tenant_id = ? AND id = ?
                        """, timestamp(next), tenant.tenantId(), row.id());
                runIds.add(insertRun(jdbc, tenant, row, now));
            }
            return runIds;
        });
    }

    /** 调度器入口：选出可执行的 run（含到期重试），由执行器逐个 claim。 */
    public List<UUID> dueRunIds(TenantContext tenant) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                        SELECT id FROM rt.report_run
                         WHERE tenant_id = ?
                           AND attempt < max_attempts
                           AND (next_retry_at IS NULL OR next_retry_at <= now())
                           AND (status IN ('pending','failed')
                                OR (status = 'running' AND started_at < now() - interval '10 minutes'))
                         ORDER BY created_at
                         LIMIT 10
                         FOR UPDATE SKIP LOCKED
                        """,
                (rs, rowNum) -> rs.getObject("id", UUID.class), tenant.tenantId()));
    }

    private UUID createRun(TenantContext tenant, ScheduleRow row, Instant now) {
        return tenantJdbc.write(tenant, jdbc -> insertRun(jdbc, tenant, row, now));
    }

    private UUID insertRun(JdbcTemplate jdbc, TenantContext tenant, ScheduleRow row, Instant now) {
        ReportRange period = ReportPeriods.periodRange(row.frequency(), row.timezone(), now);
        UUID runId = Uuid7.generate();
        jdbc.update("""
                INSERT INTO rt.report_run
                    (id, tenant_id, schedule_id, template_key, params, period_start, period_end,
                     status, attempt, max_attempts, created_at)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, 'pending', 0, ?, now())
                """, runId, tenant.tenantId(), row.id(), row.templateKey(), writeJson(row.params()),
                period.startZoned().toOffsetDateTime(),
                period.to().atStartOfDay(period.zone()).toOffsetDateTime(),
                properties.scheduler().maxAttempts());
        return runId;
    }

    private ScheduleRow requireRow(TenantContext tenant, UUID id) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<ScheduleRow> rows = jdbc.query(
                    "SELECT " + COLUMNS + " FROM rt.report_schedule"
                            + " WHERE tenant_id = ? AND id = ? AND deleted_at IS NULL",
                    (rs, rowNum) -> toRow(rs), tenant.tenantId(), id);
            if (rows.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
            }
            return rows.get(0);
        });
    }

    private ReportScheduleView require(TenantContext tenant, UUID id) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<ReportScheduleView> rows = jdbc.query(
                    "SELECT " + COLUMNS + " FROM rt.report_schedule"
                            + " WHERE tenant_id = ? AND id = ? AND deleted_at IS NULL",
                    (rs, rowNum) -> toView(rs), tenant.tenantId(), id);
            if (rows.isEmpty()) {
                throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
            }
            return rows.get(0);
        });
    }

    private Normalized normalize(ReportScheduleRequest request) {
        String name = request.name() == null ? "" : request.name().strip();
        if (name.isEmpty() || name.length() > 80) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "名称不能为空且不能超过 80 字");
        }
        ReportTemplate template = ReportTemplate.fromKey(request.templateKey());
        if (template == null) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_TEMPLATE_NOT_FOUND,
                    "未知报表模板：" + request.templateKey());
        }
        String frequency = request.frequency() == null ? "" : request.frequency().strip();
        if (!"daily".equals(frequency) && !"weekly".equals(frequency)) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "frequency 只支持 daily 或 weekly");
        }
        Integer dayOfWeek = "weekly".equals(frequency) ? request.dayOfWeek() : null;
        if ("weekly".equals(frequency) && dayOfWeek == null) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "周报必须指定 dayOfWeek（1=周一，7=周日）");
        }
        int hour = request.hourOfDay() == null ? 9 : request.hourOfDay();
        String timezone = request.timezone() == null || request.timezone().isBlank()
                ? properties.timezone() : request.timezone().strip();
        try {
            ZoneId.of(timezone);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "未知时区：" + timezone);
        }
        ReportFilter filter = reportService.validateFilter(ReportFilter.of(null, null,
                request.channel(), request.status(), request.priority(), request.source(),
                request.type()));
        List<ReportRecipient> recipients = normalizeRecipients(request.recipients());
        return new Normalized(name, template, filter.toMap(), frequency, dayOfWeek, hour, timezone,
                recipients, request.enabled() == null || request.enabled());
    }

    private List<ReportRecipient> normalizeRecipients(List<ReportRecipient> recipients) {
        if (recipients == null || recipients.isEmpty()) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "至少配置一个接收人");
        }
        if (recipients.size() > 50) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "接收人不能超过 50 个");
        }
        List<ReportRecipient> normalized = new ArrayList<>();
        for (ReportRecipient recipient : recipients) {
            if (recipient == null || recipient.type() == null || recipient.id() == null
                    || recipient.id().isBlank()) {
                throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                        "接收人格式不合法");
            }
            String type = recipient.type().strip();
            String id = recipient.id().strip();
            if (!"user".equals(type) && !"chat".equals(type)) {
                throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                        "接收人类型只支持 user 或 chat");
            }
            if ("user".equals(type)) {
                try {
                    UUID.fromString(id);
                } catch (RuntimeException ex) {
                    throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                            "用户接收人必须是合法 UUID：" + id);
                }
            }
            normalized.add(new ReportRecipient(type, id));
        }
        return normalized;
    }

    private ReportScheduleView toView(ResultSet rs) throws SQLException {
        String templateKey = rs.getString("template_key");
        ReportTemplate template = ReportTemplate.fromKey(templateKey);
        return new ReportScheduleView(
                rs.getString("id"),
                rs.getString("name"),
                templateKey,
                template == null ? templateKey : template.displayName(),
                readStringMap(rs.getString("params")),
                rs.getString("frequency"),
                (Integer) rs.getObject("day_of_week"),
                rs.getInt("hour_of_day"),
                rs.getString("timezone"),
                readRecipients(rs.getString("recipients")),
                rs.getBoolean("enabled"),
                rs.getObject("next_run_at", OffsetDateTime.class),
                rs.getObject("last_run_at", OffsetDateTime.class),
                rs.getString("last_status"),
                rs.getString("last_error"),
                rs.getString("created_by"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private ScheduleRow toRow(ResultSet rs) throws SQLException {
        return new ScheduleRow(
                rs.getObject("id", UUID.class),
                rs.getString("template_key"),
                readStringMap(rs.getString("params")),
                rs.getString("frequency"),
                (Integer) rs.getObject("day_of_week"),
                rs.getInt("hour_of_day"),
                rs.getString("timezone"));
    }

    private ReportRunView toRunView(ResultSet rs) throws SQLException {
        String templateKey = rs.getString("template_key");
        ReportTemplate template = ReportTemplate.fromKey(templateKey);
        return new ReportRunView(
                rs.getString("id"),
                rs.getString("schedule_id"),
                templateKey,
                template == null ? templateKey : template.displayName(),
                readStringMap(rs.getString("params")),
                rs.getObject("period_start", OffsetDateTime.class),
                rs.getObject("period_end", OffsetDateTime.class),
                rs.getString("status"),
                rs.getInt("attempt"),
                rs.getInt("max_attempts"),
                rs.getObject("next_retry_at", OffsetDateTime.class),
                (Integer) rs.getObject("row_count"),
                readObjectMap(rs.getString("summary")),
                rs.getString("error"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private Map<String, String> readStringMap(String json) {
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

    private Map<String, Object> readObjectMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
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

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "报表参数序列化失败", ex);
        }
    }

    private static java.sql.Timestamp timestamp(Instant instant) {
        return java.sql.Timestamp.from(instant);
    }

    private static Object[] append(List<Object> params, Object... extra) {
        List<Object> all = new ArrayList<>(params);
        java.util.Collections.addAll(all, extra);
        return all.toArray();
    }

    private static UUID parseId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.notFound(ErrorCodes.REPORT_SCHEDULE_NOT_FOUND, "定时报表不存在");
        }
    }

    private record Normalized(String name, ReportTemplate template, Map<String, String> params,
                              String frequency, Integer dayOfWeek, int hourOfDay, String timezone,
                              List<ReportRecipient> recipients, boolean enabled) {
    }

    private record ScheduleRow(UUID id, String templateKey, Map<String, String> params,
                               String frequency, Integer dayOfWeek, int hourOfDay, String timezone) {
    }
}
