package com.forge.runtime.analytics;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.report.ReportRange;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 质量看板聚合。口径见 docs/product/04-v1-detailed-design.md §10：
 * 好评率只统计有反馈答案；转人工率按会话 mode；时长用中位数避免长尾；
 * SLA 按「应达标工单」计算，首次响应应达标含已超时但尚未响应的工单。
 *
 * <p>所有查询都带 tenant_id 且运行在 {@link TenantJdbc} 的事务内，RLS 与会话上下文双重约束；
 * 渠道筛选在 SQL 层完成，不在内存里过滤。
 */
@Service
public class AnalyticsService {

    private static final List<String> CHANNELS = List.of("web", "feishu", "wecom");

    private final TenantJdbc tenantJdbc;

    public AnalyticsService(TenantJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public QualityMetrics quality(TenantContext tenant, String from, String to, String channel,
                                  String timezone, int defaultDays, int maxDays) {
        ReportRange range = ReportRange.parse(from, to,
                java.time.ZoneId.of(timezone == null || timezone.isBlank() ? "Asia/Shanghai" : timezone),
                defaultDays, maxDays);
        String channelFilter = normalizeChannel(channel);
        Instant start = range.startInstant();
        Instant end = range.endExclusiveInstant();

        return tenantJdbc.read(tenant, jdbc -> {
            SessionStat sessions = sessionStat(jdbc, tenant, start, end, channelFilter);
            MessageStat messages = messageStat(jdbc, tenant, start, end, channelFilter);
            TicketStat tickets = ticketStat(jdbc, tenant, start, end, channelFilter);
            List<QualityMetrics.Bucket> byStatus =
                    buckets(jdbc, tenant, start, end, channelFilter, "status");
            List<QualityMetrics.Bucket> bySource =
                    buckets(jdbc, tenant, start, end, channelFilter, "source");
            List<QualityMetrics.Bucket> byPriority =
                    buckets(jdbc, tenant, start, end, channelFilter, "priority");
            List<QualityMetrics.ChannelBucket> channelDistribution =
                    channelDistribution(jdbc, tenant, start, end, channelFilter);
            List<QualityMetrics.TrendPoint> trend = trend(jdbc, tenant, range, channelFilter);
            List<QualityMetrics.FallbackQuestion> fallbackQuestions =
                    fallbackQuestions(jdbc, tenant, start, end, channelFilter);
            List<QualityMetrics.Bucket> negativeReasons =
                    negativeReasons(jdbc, tenant, start, end, channelFilter);

            QualityMetrics.Overview overview = new QualityMetrics.Overview(
                    sessions.count(), messages.total(), messages.userCount(), messages.assistantCount(),
                    messages.fallbackCount(), ratio(messages.fallbackCount(), messages.assistantCount()),
                    messages.positive(), messages.negative(),
                    ratio(messages.positive(), messages.positive() + messages.negative()),
                    sessions.transferred(), ratio(sessions.transferred(), sessions.count()),
                    tickets.total(), tickets.resolved(), tickets.firstResolved(),
                    ratio(tickets.firstResolved(), tickets.resolved()),
                    tickets.firstResponseP50Seconds(), tickets.resolutionP50Seconds(),
                    tickets.firstResponseMet(), tickets.firstResponseEligible(),
                    ratio(tickets.firstResponseMet(), tickets.firstResponseEligible()),
                    tickets.resolveMet(), tickets.resolveEligible(),
                    ratio(tickets.resolveMet(), tickets.resolveEligible()),
                    messages.p50LatencyMs());
            return new QualityMetrics(
                    new QualityMetrics.Range(range.from().toString(), range.to().toString(),
                            range.zoneId()),
                    overview, byStatus, bySource, byPriority, channelDistribution, trend,
                    fallbackQuestions, negativeReasons);
        });
    }

    private SessionStat sessionStat(JdbcTemplate jdbc, TenantContext tenant, Instant start,
                                    Instant end, String channel) {
        return jdbc.queryForObject("""
                        SELECT count(*) AS total,
                               count(*) FILTER (WHERE mode IN ('collab','human')) AS transferred
                          FROM rt.session
                         WHERE tenant_id = ? AND status <> 'deleted'
                           AND created_at >= ? AND created_at < ?
                           AND (?::text IS NULL OR channel = ?)
                        """,
                (rs, rowNum) -> new SessionStat(rs.getLong("total"), rs.getLong("transferred")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
    }

    private MessageStat messageStat(JdbcTemplate jdbc, TenantContext tenant, Instant start,
                                    Instant end, String channel) {
        return jdbc.queryForObject("""
                        SELECT count(*) AS total,
                               count(*) FILTER (WHERE m.role = 'user') AS user_count,
                               count(*) FILTER (WHERE m.role = 'assistant') AS assistant_count,
                               count(*) FILTER (WHERE m.role = 'assistant' AND m.fallback) AS fallback_count,
                               count(*) FILTER (WHERE m.role = 'assistant'
                                                  AND m.feedback = 'positive') AS positive,
                               count(*) FILTER (WHERE m.role = 'assistant'
                                                  AND m.feedback = 'negative') AS negative,
                               percentile_cont(0.5) WITHIN GROUP (ORDER BY m.latency_ms)
                                   FILTER (WHERE m.role = 'assistant'
                                             AND m.latency_ms IS NOT NULL) AS p50_latency
                          FROM rt.session_message m
                          JOIN rt.session s ON s.id = m.session_id AND s.tenant_id = m.tenant_id
                           AND s.status <> 'deleted'
                         WHERE m.tenant_id = ? AND m.created_at >= ? AND m.created_at < ?
                           AND (?::text IS NULL OR s.channel = ?)
                        """,
                (rs, rowNum) -> new MessageStat(rs.getLong("total"), rs.getLong("user_count"),
                        rs.getLong("assistant_count"), rs.getLong("fallback_count"),
                        rs.getLong("positive"), rs.getLong("negative"),
                        nullableLong(rs, "p50_latency")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
    }

    private TicketStat ticketStat(JdbcTemplate jdbc, TenantContext tenant, Instant start,
                                  Instant end, String channel) {
        return jdbc.queryForObject("""
                        SELECT count(*) AS total,
                               count(*) FILTER (WHERE status IN ('resolved','closed')
                                                  AND resolved_at IS NOT NULL) AS resolved,
                               count(*) FILTER (WHERE status IN ('resolved','closed')
                                                  AND resolved_at IS NOT NULL
                                                  AND reopen_count = 0) AS first_resolved,
                               percentile_cont(0.5) WITHIN GROUP (
                                   ORDER BY EXTRACT(EPOCH FROM (first_responded_at - created_at)))
                                   FILTER (WHERE first_responded_at IS NOT NULL) AS first_p50,
                               percentile_cont(0.5) WITHIN GROUP (
                                   ORDER BY EXTRACT(EPOCH FROM (resolved_at - created_at)))
                                   FILTER (WHERE resolved_at IS NOT NULL) AS resolve_p50,
                               count(*) FILTER (WHERE first_responded_at IS NOT NULL
                                                  AND first_responded_at <= first_response_due_at)
                                   AS first_met,
                               count(*) FILTER (WHERE first_response_due_at <= now()
                                                  OR first_responded_at IS NOT NULL)
                                   AS first_eligible,
                               count(*) FILTER (WHERE resolved_at IS NOT NULL
                                                  AND resolved_at <= resolve_due_at) AS resolve_met,
                               count(*) FILTER (WHERE resolved_at IS NOT NULL) AS resolve_eligible
                          FROM rt.ticket
                         WHERE tenant_id = ? AND created_at >= ? AND created_at < ?
                           AND (?::text IS NULL
                                OR (?::text = 'web' AND source IN ('web_ask','manual'))
                                OR (?::text = 'feishu' AND source IN ('feishu_dm','feishu_group'))
                                OR (?::text = 'wecom' AND source IN ('wecom_dm','wecom_group')))
                        """,
                (rs, rowNum) -> new TicketStat(rs.getLong("total"), rs.getLong("resolved"),
                        rs.getLong("first_resolved"), nullableLong(rs, "first_p50"),
                        nullableLong(rs, "resolve_p50"), rs.getLong("first_met"),
                        rs.getLong("first_eligible"), rs.getLong("resolve_met"),
                        rs.getLong("resolve_eligible")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel, channel,
                channel);
    }

    private List<QualityMetrics.Bucket> buckets(JdbcTemplate jdbc, TenantContext tenant, Instant start,
                                                Instant end, String channel, String dimension) {
        String column = switch (dimension) {
            case "status" -> "status";
            case "source" -> "source";
            case "priority" -> "priority";
            default -> throw new IllegalArgumentException("未知维度：" + dimension);
        };
        String timeCondition = "created_at >= ? AND created_at < ?";
        String sql = "SELECT " + column + " AS key, count(*) AS count FROM rt.ticket"
                + " WHERE tenant_id = ? AND " + timeCondition
                + " AND (?::text IS NULL"
                + " OR (?::text = 'web' AND source IN ('web_ask','manual'))"
                + " OR (?::text = 'feishu' AND source IN ('feishu_dm','feishu_group'))"
                + " OR (?::text = 'wecom' AND source IN ('wecom_dm','wecom_group')))"
                + " GROUP BY " + column + " ORDER BY count DESC, key";
        return jdbc.query(sql,
                (rs, rowNum) -> new QualityMetrics.Bucket(rs.getString("key"), rs.getLong("count")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel, channel,
                channel);
    }

    private List<QualityMetrics.ChannelBucket> channelDistribution(JdbcTemplate jdbc,
                                                                    TenantContext tenant,
                                                                    Instant start, Instant end,
                                                                    String channel) {
        Map<String, long[]> merged = new LinkedHashMap<>();
        jdbc.query("""
                        SELECT channel AS key, count(*) AS count
                          FROM rt.session
                         WHERE tenant_id = ? AND status <> 'deleted'
                           AND created_at >= ? AND created_at < ?
                           AND (?::text IS NULL OR channel = ?)
                         GROUP BY channel
                        """,
                rs -> {
                    long[] values = merged.computeIfAbsent(rs.getString("key"), key -> new long[6]);
                    values[0] = rs.getLong("count");
                }, tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
        jdbc.query("""
                        SELECT s.channel AS key, count(*) AS total,
                               count(*) FILTER (WHERE m.fallback) AS fallback,
                               count(*) FILTER (WHERE m.feedback = 'positive') AS positive,
                               count(*) FILTER (WHERE m.feedback = 'negative') AS negative
                          FROM rt.session_message m
                          JOIN rt.session s ON s.id = m.session_id AND s.tenant_id = m.tenant_id
                           AND s.status <> 'deleted'
                         WHERE m.tenant_id = ? AND m.created_at >= ? AND m.created_at < ?
                           AND (?::text IS NULL OR s.channel = ?)
                         GROUP BY s.channel
                        """,
                rs -> {
                    long[] values = merged.computeIfAbsent(rs.getString("key"), key -> new long[6]);
                    values[1] = rs.getLong("total");
                    values[2] = rs.getLong("fallback");
                    values[4] = rs.getLong("positive");
                    values[5] = rs.getLong("negative");
                }, tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
        jdbc.query("""
                        SELECT CASE WHEN source IN ('feishu_dm','feishu_group') THEN 'feishu'
                                    WHEN source IN ('wecom_dm','wecom_group') THEN 'wecom'
                                    ELSE 'web' END AS key,
                               count(*) AS count
                          FROM rt.ticket
                         WHERE tenant_id = ? AND created_at >= ? AND created_at < ?
                           AND (?::text IS NULL
                                OR (?::text = 'web' AND source IN ('web_ask','manual'))
                                OR (?::text = 'feishu' AND source IN ('feishu_dm','feishu_group'))
                                OR (?::text = 'wecom' AND source IN ('wecom_dm','wecom_group')))
                         GROUP BY 1
                        """,
                rs -> {
                    long[] values = merged.computeIfAbsent(rs.getString("key"), key -> new long[6]);
                    values[3] = rs.getLong("count");
                }, tenant.tenantId(), timestamp(start), timestamp(end), channel, channel, channel,
                channel);
        List<QualityMetrics.ChannelBucket> result = new ArrayList<>();
        merged.forEach((key, values) -> result.add(new QualityMetrics.ChannelBucket(
                key, values[0], values[1], values[2], ratio(values[2], values[1]),
                values[4], values[5], ratio(values[4], values[4] + values[5]), values[3])));
        result.sort((left, right) -> Long.compare(right.sessions(), left.sessions()));
        return result;
    }

    private List<QualityMetrics.TrendPoint> trend(JdbcTemplate jdbc, TenantContext tenant,
                                                   ReportRange range, String channel) {
        return jdbc.query("""
                        WITH days AS (
                            SELECT generate_series(?::date, ?::date, interval '1 day')::date AS day
                        ),
                        s AS (
                            SELECT (created_at AT TIME ZONE ?)::date AS day, count(*) AS sessions
                              FROM rt.session
                             WHERE tenant_id = ? AND status <> 'deleted'
                               AND created_at >= ? AND created_at < ?
                               AND (?::text IS NULL OR channel = ?)
                             GROUP BY 1
                        ),
                        m AS (
                            SELECT (m.created_at AT TIME ZONE ?)::date AS day,
                                   count(*) AS messages,
                                   count(*) FILTER (WHERE m.fallback) AS fallback
                              FROM rt.session_message m
                              JOIN rt.session ss ON ss.id = m.session_id AND ss.tenant_id = m.tenant_id
                               AND ss.status <> 'deleted'
                             WHERE m.tenant_id = ? AND m.created_at >= ? AND m.created_at < ?
                               AND (?::text IS NULL OR ss.channel = ?)
                             GROUP BY 1
                        ),
                        t AS (
                            SELECT (created_at AT TIME ZONE ?)::date AS day,
                                   count(*) AS tickets,
                                   count(*) FILTER (WHERE resolved_at IS NOT NULL) AS resolved
                              FROM rt.ticket
                             WHERE tenant_id = ? AND created_at >= ? AND created_at < ?
                               AND (?::text IS NULL
                                    OR (?::text = 'web' AND source IN ('web_ask','manual'))
                                    OR (?::text = 'feishu' AND source IN ('feishu_dm','feishu_group'))
                                OR (?::text = 'wecom' AND source IN ('wecom_dm','wecom_group')))
                             GROUP BY 1
                        )
                        SELECT to_char(d.day, 'YYYY-MM-DD') AS day,
                               coalesce(s.sessions, 0) AS sessions,
                               coalesce(m.messages, 0) AS messages,
                               coalesce(m.fallback, 0) AS fallback,
                               coalesce(t.tickets, 0) AS tickets,
                               coalesce(t.resolved, 0) AS resolved
                          FROM days d
                          LEFT JOIN s ON s.day = d.day
                          LEFT JOIN m ON m.day = d.day
                          LEFT JOIN t ON t.day = d.day
                         ORDER BY d.day
                        """,
                (rs, rowNum) -> new QualityMetrics.TrendPoint(rs.getString("day"),
                        rs.getLong("sessions"), rs.getLong("messages"), rs.getLong("fallback"),
                        rs.getLong("tickets"), rs.getLong("resolved")),
                java.sql.Date.valueOf(range.from()), java.sql.Date.valueOf(range.to()),
                range.zoneId(), tenant.tenantId(), timestamp(range.startInstant()),
                timestamp(range.endExclusiveInstant()), channel, channel,
                range.zoneId(), tenant.tenantId(), timestamp(range.startInstant()),
                timestamp(range.endExclusiveInstant()), channel, channel,
                range.zoneId(), tenant.tenantId(), timestamp(range.startInstant()),
                timestamp(range.endExclusiveInstant()), channel, channel, channel, channel);
    }

    private List<QualityMetrics.FallbackQuestion> fallbackQuestions(JdbcTemplate jdbc,
                                                                     TenantContext tenant,
                                                                     Instant start, Instant end,
                                                                     String channel) {
        return jdbc.query("""
                        SELECT q.content AS question, count(*) AS count
                          FROM rt.session_message a
                          JOIN rt.session s ON s.id = a.session_id AND s.tenant_id = a.tenant_id
                           AND s.status <> 'deleted'
                          JOIN LATERAL (
                              SELECT u.content
                                FROM rt.session_message u
                               WHERE u.tenant_id = a.tenant_id AND u.session_id = a.session_id
                                 AND u.role = 'user' AND u.created_at <= a.created_at
                               ORDER BY u.created_at DESC, u.id DESC
                               LIMIT 1
                          ) q ON true
                         WHERE a.tenant_id = ? AND a.role = 'assistant' AND a.fallback
                           AND a.created_at >= ? AND a.created_at < ?
                           AND (?::text IS NULL OR s.channel = ?)
                         GROUP BY q.content
                         ORDER BY count DESC, question
                         LIMIT 10
                        """,
                (rs, rowNum) -> new QualityMetrics.FallbackQuestion(rs.getString("question"),
                        rs.getLong("count")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
    }

    private List<QualityMetrics.Bucket> negativeReasons(JdbcTemplate jdbc, TenantContext tenant,
                                                        Instant start, Instant end, String channel) {
        return jdbc.query("""
                        SELECT coalesce(m.feedback_reason, 'unspecified') AS key, count(*) AS count
                          FROM rt.session_message m
                          JOIN rt.session s ON s.id = m.session_id AND s.tenant_id = m.tenant_id
                           AND s.status <> 'deleted'
                         WHERE m.tenant_id = ? AND m.role = 'assistant' AND m.feedback = 'negative'
                           AND m.created_at >= ? AND m.created_at < ?
                           AND (?::text IS NULL OR s.channel = ?)
                         GROUP BY 1
                         ORDER BY count DESC, key
                        """,
                (rs, rowNum) -> new QualityMetrics.Bucket(rs.getString("key"), rs.getLong("count")),
                tenant.tenantId(), timestamp(start), timestamp(end), channel, channel);
    }

    private static String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return null;
        }
        String normalized = channel.strip();
        if (!CHANNELS.contains(normalized)) {
            throw ForgeException.badRequest(ErrorCodes.REPORT_PARAMETER_INVALID,
                    "渠道只支持 web、feishu 或 wecom");
        }
        return normalized;
    }

    private static java.sql.Timestamp timestamp(Instant instant) {
        return java.sql.Timestamp.from(instant);
    }

    private static Double ratio(long numerator, long denominator) {
        if (denominator <= 0) {
            return null;
        }
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value instanceof Number number ? Math.round(number.doubleValue()) : null;
    }

    private record SessionStat(long count, long transferred) {
    }

    private record MessageStat(long total, long userCount, long assistantCount, long fallbackCount,
                               long positive, long negative, Long p50LatencyMs) {
    }

    private record TicketStat(long total, long resolved, long firstResolved,
                              Long firstResponseP50Seconds, Long resolutionP50Seconds,
                              long firstResponseMet, long firstResponseEligible,
                              long resolveMet, long resolveEligible) {
    }
}
