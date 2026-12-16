package com.forge.runtime.report;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.analytics.AnalyticsService;
import com.forge.runtime.analytics.QualityMetrics;
import com.forge.runtime.config.ReportProperties;
import com.forge.runtime.db.TenantJdbc;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 报表查询：内置模板 + 参数化 SQL + 分页 + CSV。
 *
 * <p>模板 SQL 全部以 tenant_id 开头并走 {@link TenantJdbc}，RLS 与会话变量同时生效；
 * 「质量概览」「渠道分布」直接复用 {@link AnalyticsService}，保证看板与报表同名指标口径一致。
 * 导出上限由配置控制，超限要求缩小时间范围，不静默截断。
 */
@Service
public class ReportService {

    private static final Set<String> CHANNELS = Set.of("web", "feishu");
    private static final Set<String> STATUSES = Set.of("pending", "in_progress", "pending_approval",
            "pending_confirm", "resolved", "closed", "transferred");
    private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");
    private static final Set<String> TYPES = Set.of("consult", "incident", "complaint", "request", "other");
    private static final Set<String> SOURCES = Set.of("web_ask", "feishu_dm", "feishu_group", "manual");

    private final TenantJdbc tenantJdbc;
    private final AnalyticsService analyticsService;
    private final ReportProperties properties;

    public ReportService(TenantJdbc tenantJdbc, AnalyticsService analyticsService,
                         ReportProperties properties) {
        this.tenantJdbc = tenantJdbc;
        this.analyticsService = analyticsService;
        this.properties = properties;
    }

    public List<TemplateView> templates() {
        return List.of(ReportTemplate.values()).stream()
                .map(template -> new TemplateView(template.key(), template.displayName(),
                        template.description(), template.columns()))
                .toList();
    }

    public ReportResult query(TenantContext tenant, String templateKey, ReportFilter rawFilter,
                              int page, int pageSize) {
        ReportTemplate template = requireTemplate(templateKey);
        ReportFilter filter = validateFilter(rawFilter);
        ReportRange range = range(filter);
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), properties.maxPageSize());
        return switch (template) {
            case QUALITY_OVERVIEW -> computed(template, range, safePage, safeSize,
                    overviewRows(tenant, range, filter));
            case CHANNEL_SUMMARY -> computed(template, range, safePage, safeSize,
                    channelRows(tenant, range, filter));
            default -> sqlQuery(tenant, template, range, filter, safePage, safeSize);
        };
    }

    public CsvExport export(TenantContext tenant, String templateKey, ReportFilter rawFilter) {
        ReportTemplate template = requireTemplate(templateKey);
        ReportFilter filter = validateFilter(rawFilter);
        ReportRange range = range(filter);
        ReportResult result = queryAll(tenant, template, range, filter);
        String filename = template.key() + "-" + range.from() + "-" + range.to() + ".csv";
        return new CsvExport(filename, result.toCsv(range.zone()), result.total());
    }

    /** 取全量结果（受 maxExportRows 限制），用于 CSV 导出与定时报表生成。 */
    public ReportResult queryAll(TenantContext tenant, ReportTemplate template, ReportRange range,
                                 ReportFilter filter) {
        if (template == ReportTemplate.QUALITY_OVERVIEW || template == ReportTemplate.CHANNEL_SUMMARY) {
            List<Map<String, Object>> rows = template == ReportTemplate.QUALITY_OVERVIEW
                    ? overviewRows(tenant, range, filter) : channelRows(tenant, range, filter);
            return new ReportResult(template.key(), template.displayName(),
                    new ReportResult.Range(range.from().toString(), range.to().toString(), range.zoneId()),
                    template.columns(), rows, rows.size(), 1, rows.size(), now());
        }
        SqlSpec spec = spec(template, tenant, range, filter);
        long total = count(tenant, spec);
        if (total > properties.maxExportRows()) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "报表数据 " + total + " 行，超过上限 " + properties.maxExportRows()
                            + " 行，请缩小时间范围或增加筛选条件");
        }
        List<Map<String, Object>> rows = tenantJdbc.read(tenant, jdbc ->
                jdbc.query(spec.sql() + " ORDER BY " + spec.orderBy() + " LIMIT ? OFFSET ?",
                        (rs, rowNum) -> mapRow(rs, template),
                        append(spec.params(), properties.maxExportRows(), 0)));
        return new ReportResult(template.key(), template.displayName(),
                new ReportResult.Range(range.from().toString(), range.to().toString(), range.zoneId()),
                template.columns(), rows, total, 1, rows.size(), now());
    }

    private ReportResult sqlQuery(TenantContext tenant, ReportTemplate template, ReportRange range,
                                  ReportFilter filter, int page, int pageSize) {
        SqlSpec spec = spec(template, tenant, range, filter);
        long total = count(tenant, spec);
        long offset = (long) (page - 1) * pageSize;
        List<Map<String, Object>> rows = tenantJdbc.read(tenant, jdbc ->
                jdbc.query(spec.sql() + " ORDER BY " + spec.orderBy() + " LIMIT ? OFFSET ?",
                        (rs, rowNum) -> mapRow(rs, template),
                        append(spec.params(), pageSize, offset)));
        return new ReportResult(template.key(), template.displayName(),
                new ReportResult.Range(range.from().toString(), range.to().toString(), range.zoneId()),
                template.columns(), rows, total, page, pageSize, now());
    }

    private long count(TenantContext tenant, SqlSpec spec) {
        Long total = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM (" + spec.sql() + ") report_rows", Long.class,
                spec.params().toArray()));
        return total == null ? 0 : total;
    }

    private ReportResult computed(ReportTemplate template, ReportRange range, int page, int pageSize,
                                  List<Map<String, Object>> allRows) {
        int from = Math.min((page - 1) * pageSize, allRows.size());
        int to = Math.min(from + pageSize, allRows.size());
        return new ReportResult(template.key(), template.displayName(),
                new ReportResult.Range(range.from().toString(), range.to().toString(), range.zoneId()),
                template.columns(), allRows.subList(from, to), allRows.size(), page, pageSize, now());
    }

    private List<Map<String, Object>> overviewRows(TenantContext tenant, ReportRange range,
                                                    ReportFilter filter) {
        QualityMetrics metrics = analyticsService.quality(tenant, range.from().toString(),
                range.to().toString(), filter.channel(), range.zoneId(),
                properties.defaultDays(), properties.maxDays());
        QualityMetrics.Overview overview = metrics.overview();
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(metric("会话量", overview.sessionCount(), "次",
                "时间范围内创建的会话数，已删除会话不计入。"));
        rows.add(metric("消息量", overview.messageCount(), "条",
                "时间范围内的用户与助手消息总数。"));
        rows.add(metric("兜底率", percent(overview.fallbackRate()), "%",
                "兜底答案数 ÷ 助手答案数；无命中或低置信会走兜底。"));
        rows.add(metric("答案好评率", percent(overview.positiveRate()), "%",
                "👍 ÷（👍 + 👎），仅统计有反馈答案，无反馈不计入分母。"));
        rows.add(metric("转人工率", percent(overview.transferRate()), "%",
                "转人工或转工单会话数 ÷ 总会话数，用户主动点「人工」也计入。"));
        rows.add(metric("工单量", overview.ticketCount(), "件", "时间范围内创建的工单数。"));
        rows.add(metric("已解决工单", overview.resolvedTickets(), "件",
                "状态为已解决或已关闭且已写入解决时间的工单。"));
        rows.add(metric("一次解决率", percent(overview.firstResolveRate()), "%",
                "首次解决且未重开的工单 ÷ 已解决工单。"));
        rows.add(metric("首次响应中位数", secondsToMinutes(overview.firstResponseP50Seconds()), "分钟",
                "首次响应时间减创建时间的中位数，避免长尾扭曲。"));
        rows.add(metric("解决时长中位数", secondsToMinutes(overview.resolutionP50Seconds()), "分钟",
                "解决时间减创建时间的中位数，待审批耗时未单独剔除。"));
        rows.add(metric("首次响应 SLA 达成率", percent(overview.firstResponseSlaRate()), "%",
                "按时首次响应工单 ÷ 应响应工单（含已超时未响应）。"));
        rows.add(metric("解决 SLA 达成率", percent(overview.resolveSlaRate()), "%",
                "在解决时限内完成的工单 ÷ 已解决工单。"));
        rows.add(metric("回答耗时中位数", overview.p50LatencyMs(), "毫秒",
                "助手答案生成耗时的中位数，含检索与模型调用。"));
        return rows;
    }

    private List<Map<String, Object>> channelRows(TenantContext tenant, ReportRange range,
                                                   ReportFilter filter) {
        QualityMetrics metrics = analyticsService.quality(tenant, range.from().toString(),
                range.to().toString(), filter.channel(), range.zoneId(),
                properties.defaultDays(), properties.maxDays());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (QualityMetrics.ChannelBucket bucket : metrics.channelDistribution()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("channel", channelLabel(bucket.channel()));
            row.put("sessions", bucket.sessions());
            row.put("messages", bucket.messages());
            row.put("fallbackAnswers", bucket.fallbackAnswers());
            row.put("fallbackRate", percent(bucket.fallbackRate()));
            row.put("positive", bucket.positive());
            row.put("negative", bucket.negative());
            row.put("positiveRate", percent(bucket.positiveRate()));
            row.put("tickets", bucket.tickets());
            rows.add(row);
        }
        return rows;
    }

    private SqlSpec spec(ReportTemplate template, TenantContext tenant, ReportRange range,
                         ReportFilter filter) {
        return switch (template) {
            case SESSION_DAILY -> sessionDaily(tenant, range, filter);
            case TICKET_DETAIL -> ticketDetail(tenant, range, filter);
            case TICKET_BREAKDOWN -> ticketBreakdown(tenant, range, filter);
            case TICKET_SLA -> ticketSla(tenant, range, filter);
            case NEGATIVE_FEEDBACK -> negativeFeedback(tenant, range, filter);
            default -> throw new IllegalStateException("模板不需要 SQL：" + template.key());
        };
    }

    private SqlSpec sessionDaily(TenantContext tenant, ReportRange range, ReportFilter filter) {
        String sql = """
                WITH days AS (
                    SELECT generate_series(?::date, ?::date, interval '1 day')::date AS day
                ),
                s AS (
                    SELECT (ss.created_at AT TIME ZONE ?)::date AS day, count(*) AS sessions
                      FROM rt.session ss
                     WHERE ss.tenant_id = ? AND ss.status <> 'deleted'
                       AND ss.created_at >= ? AND ss.created_at < ?
                       AND (?::text IS NULL OR ss.channel = ?)
                     GROUP BY 1
                ),
                m AS (
                    SELECT (m.created_at AT TIME ZONE ?)::date AS day,
                           count(*) AS messages,
                           count(*) FILTER (WHERE m.role = 'assistant') AS assistant_count,
                           count(*) FILTER (WHERE m.role = 'assistant' AND m.fallback) AS fallback_count,
                           count(*) FILTER (WHERE m.role = 'assistant' AND m.feedback = 'positive') AS positive,
                           count(*) FILTER (WHERE m.role = 'assistant' AND m.feedback = 'negative') AS negative
                      FROM rt.session_message m
                      JOIN rt.session ss ON ss.id = m.session_id AND ss.tenant_id = m.tenant_id
                       AND ss.status <> 'deleted'
                     WHERE m.tenant_id = ? AND m.created_at >= ? AND m.created_at < ?
                       AND (?::text IS NULL OR ss.channel = ?)
                     GROUP BY 1
                )
                SELECT to_char(d.day, 'YYYY-MM-DD') AS "date",
                       coalesce(s.sessions, 0) AS "sessions",
                       coalesce(m.messages, 0) AS "messages",
                       coalesce(m.fallback_count, 0) AS "fallbackAnswers",
                       round(100.0 * coalesce(m.fallback_count, 0)
                             / NULLIF(m.assistant_count, 0), 2) AS "fallbackRate",
                       coalesce(m.positive, 0) AS "positive",
                       coalesce(m.negative, 0) AS "negative",
                       round(100.0 * coalesce(m.positive, 0)
                             / NULLIF(coalesce(m.positive, 0) + coalesce(m.negative, 0), 0), 2)
                           AS "positiveRate"
                  FROM days d
                  LEFT JOIN s ON s.day = d.day
                  LEFT JOIN m ON m.day = d.day
                """;
        List<Object> params = new ArrayList<>();
        params.add(java.sql.Date.valueOf(range.from()));
        params.add(java.sql.Date.valueOf(range.to()));
        params.add(range.zoneId());
        params.add(tenant.tenantId());
        params.add(timestamp(range.startInstant()));
        params.add(timestamp(range.endExclusiveInstant()));
        params.add(filter.channel());
        params.add(filter.channel());
        params.add(range.zoneId());
        params.add(tenant.tenantId());
        params.add(timestamp(range.startInstant()));
        params.add(timestamp(range.endExclusiveInstant()));
        params.add(filter.channel());
        params.add(filter.channel());
        return new SqlSpec(sql, "\"date\"", params);
    }

    private SqlSpec ticketDetail(TenantContext tenant, ReportRange range, ReportFilter filter) {
        StringBuilder where = ticketWhere(tenant, range, filter);
        List<Object> params = ticketParams(tenant, range, filter);
        String sql = "SELECT t.ticket_no AS \"ticketNo\", t.title AS \"title\","
                + " t.type AS \"type\", t.priority AS \"priority\", t.status AS \"status\","
                + " t.source AS \"source\", t.requester_name AS \"requesterName\","
                + " t.assignee_name AS \"assigneeName\", t.created_at AS \"createdAt\","
                + " t.first_responded_at AS \"firstRespondedAt\", t.resolved_at AS \"resolvedAt\","
                + " CASE WHEN t.resolved_at IS NULL THEN NULL"
                + " ELSE t.resolved_at <= t.resolve_due_at END AS \"resolveSlaMet\""
                + " FROM rt.ticket t" + where;
        return new SqlSpec(sql, "\"createdAt\" DESC, \"ticketNo\" DESC", params);
    }

    private SqlSpec ticketBreakdown(TenantContext tenant, ReportRange range, ReportFilter filter) {
        StringBuilder where = ticketWhere(tenant, range, filter);
        List<Object> baseParams = ticketParams(tenant, range, filter);
        List<Object> params = new ArrayList<>();
        String sql = "SELECT 'status' AS \"dimension\", t.status AS \"key\", count(*) AS \"count\""
                + " FROM rt.ticket t" + where + " GROUP BY t.status"
                + " UNION ALL "
                + "SELECT 'source' AS \"dimension\", t.source AS \"key\", count(*) AS \"count\""
                + " FROM rt.ticket t" + where + " GROUP BY t.source"
                + " UNION ALL "
                + "SELECT 'priority' AS \"dimension\", t.priority AS \"key\", count(*) AS \"count\""
                + " FROM rt.ticket t" + where + " GROUP BY t.priority";
        params.addAll(baseParams);
        params.addAll(baseParams);
        params.addAll(baseParams);
        return new SqlSpec(sql, "\"dimension\", \"count\" DESC, \"key\"", params);
    }

    private SqlSpec ticketSla(TenantContext tenant, ReportRange range, ReportFilter filter) {
        StringBuilder where = ticketWhere(tenant, range, filter);
        List<Object> params = ticketParams(tenant, range, filter);
        String sql = "SELECT t.priority AS \"priority\", count(*) AS \"total\","
                + " count(*) FILTER (WHERE t.resolved_at IS NOT NULL) AS \"resolved\","
                + " round((percentile_cont(0.5) WITHIN GROUP (ORDER BY"
                + " EXTRACT(EPOCH FROM (t.first_responded_at - t.created_at))) FILTER"
                + " (WHERE t.first_responded_at IS NOT NULL))::numeric / 60.0, 2)"
                + " AS \"firstResponseP50Minutes\","
                + " round((percentile_cont(0.5) WITHIN GROUP (ORDER BY"
                + " EXTRACT(EPOCH FROM (t.resolved_at - t.created_at))) FILTER"
                + " (WHERE t.resolved_at IS NOT NULL))::numeric / 60.0, 2)"
                + " AS \"resolutionP50Minutes\","
                + " round(100.0 * count(*) FILTER (WHERE t.first_responded_at IS NOT NULL"
                + " AND t.first_responded_at <= t.first_response_due_at)"
                + " / NULLIF(count(*) FILTER (WHERE t.first_response_due_at <= now()"
                + " OR t.first_responded_at IS NOT NULL), 0), 2)"
                + " AS \"firstResponseSlaRate\","
                + " round(100.0 * count(*) FILTER (WHERE t.resolved_at IS NOT NULL"
                + " AND t.resolved_at <= t.resolve_due_at)"
                + " / NULLIF(count(*) FILTER (WHERE t.resolved_at IS NOT NULL), 0), 2)"
                + " AS \"resolveSlaRate\""
                + " FROM rt.ticket t" + where + " GROUP BY t.priority";
        return new SqlSpec(sql, "\"priority\"", params);
    }

    private SqlSpec negativeFeedback(TenantContext tenant, ReportRange range, ReportFilter filter) {
        String sql = """
                SELECT m.id AS "messageId", m.session_id AS "sessionId",
                       coalesce(m.feedback_reason, 'unspecified') AS "reason",
                       m.feedback_comment AS "comment", ss.channel AS "channel",
                       m.created_at AS "createdAt"
                  FROM rt.session_message m
                  JOIN rt.session ss ON ss.id = m.session_id AND ss.tenant_id = m.tenant_id
                   AND ss.status <> 'deleted'
                 WHERE m.tenant_id = ? AND m.role = 'assistant' AND m.feedback = 'negative'
                   AND m.created_at >= ? AND m.created_at < ?
                   AND (?::text IS NULL OR ss.channel = ?)
                """;
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        params.add(timestamp(range.startInstant()));
        params.add(timestamp(range.endExclusiveInstant()));
        params.add(filter.channel());
        params.add(filter.channel());
        return new SqlSpec(sql, "\"createdAt\" DESC, \"messageId\" DESC", params);
    }

    private StringBuilder ticketWhere(TenantContext tenant, ReportRange range, ReportFilter filter) {
        StringBuilder where = new StringBuilder(
                " WHERE t.tenant_id = ? AND t.created_at >= ? AND t.created_at < ?");
        where.append(" AND (?::text IS NULL")
                .append(" OR (?::text = 'web' AND t.source IN ('web_ask','manual'))")
                .append(" OR (?::text = 'feishu' AND t.source IN ('feishu_dm','feishu_group')))");
        if (filter.status() != null) {
            where.append(" AND t.status = ?");
        }
        if (filter.priority() != null) {
            where.append(" AND t.priority = ?");
        }
        if (filter.source() != null) {
            where.append(" AND t.source = ?");
        }
        if (filter.type() != null) {
            where.append(" AND t.type = ?");
        }
        return where;
    }

    private List<Object> ticketParams(TenantContext tenant, ReportRange range, ReportFilter filter) {
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        params.add(timestamp(range.startInstant()));
        params.add(timestamp(range.endExclusiveInstant()));
        params.add(filter.channel());
        params.add(filter.channel());
        params.add(filter.channel());
        if (filter.status() != null) {
            params.add(filter.status());
        }
        if (filter.priority() != null) {
            params.add(filter.priority());
        }
        if (filter.source() != null) {
            params.add(filter.source());
        }
        if (filter.type() != null) {
            params.add(filter.type());
        }
        return params;
    }

    private Map<String, Object> mapRow(ResultSet rs, ReportTemplate template) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        for (ReportTemplate.ReportColumn column : template.columns()) {
            row.put(column.key(), rs.getObject(column.key()));
        }
        return row;
    }

    private ReportTemplate requireTemplate(String key) {
        ReportTemplate template = ReportTemplate.fromKey(key);
        if (template == null) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_TEMPLATE_NOT_FOUND,
                    "未知报表模板：" + key);
        }
        return template;
    }

    public ReportFilter validateFilter(ReportFilter filter) {
        if (filter == null) {
            return ReportFilter.of(null, null, null, null, null, null, null);
        }
        validate(filter.channel(), CHANNELS, "渠道");
        validate(filter.status(), STATUSES, "状态");
        validate(filter.priority(), PRIORITIES, "优先级");
        validate(filter.source(), SOURCES, "来源");
        validate(filter.type(), TYPES, "类型");
        return filter;
    }

    private ReportRange range(ReportFilter filter) {
        return ReportRange.parse(filter.from(), filter.to(),
                java.time.ZoneId.of(properties.timezone()), properties.defaultDays(),
                properties.maxDays());
    }

    private static void validate(String value, Set<String> allowed, String label) {
        if (value != null && !allowed.contains(value)) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "未知" + label + "：" + value);
        }
    }

    private static Map<String, Object> metric(String name, Number value, String unit,
                                              String definition) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("metric", name);
        row.put("value", value);
        row.put("unit", unit);
        row.put("definition", definition);
        return row;
    }

    private static Double percent(Double ratio) {
        if (ratio == null) {
            return null;
        }
        return BigDecimal.valueOf(ratio * 100).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static Double secondsToMinutes(Long seconds) {
        if (seconds == null) {
            return null;
        }
        return BigDecimal.valueOf(seconds / 60.0).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static String channelLabel(String channel) {
        if (channel == null) {
            return "未知";
        }
        return switch (channel.toLowerCase(Locale.ROOT)) {
            case "web" -> "Web";
            case "feishu" -> "飞书";
            default -> channel;
        };
    }

    private static java.sql.Timestamp timestamp(java.time.Instant instant) {
        return java.sql.Timestamp.from(instant);
    }

    private static Object[] append(List<Object> params, Object... extra) {
        List<Object> all = new ArrayList<>(params);
        java.util.Collections.addAll(all, extra);
        return all.toArray();
    }

    private static String now() {
        return OffsetDateTime.now(ZoneOffset.UTC).toString();
    }

    private record SqlSpec(String sql, String orderBy, List<Object> params) {
    }

    public record TemplateView(String key, String name, String description,
                               List<ReportTemplate.ReportColumn> columns) {
    }

    public record CsvExport(String filename, String content, long rowCount) {
    }
}
