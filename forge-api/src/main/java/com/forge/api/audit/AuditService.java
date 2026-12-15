package com.forge.api.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.db.TenantRlsSupport;
import com.forge.common.error.ForgeException;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.util.Hashes;
import com.forge.contracts.audit.AuditEventCommand;
import com.forge.contracts.audit.AuditLogView;
import com.forge.contracts.common.PageResponse;
import com.forge.spi.audit.AuditSink;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 审计写入与查询。
 *
 * <p>写入按租户串行：chain_head 行锁 + 自增 seq + SHA-256 哈希链，保证可校验、不可悄悄篡改。
 * 应用角色只有 INSERT/SELECT 权限（见迁移脚本授权），无 UPDATE/DELETE。
 */
@Service
public class AuditService implements AuditSink {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AuditService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void write(List<AuditEventCommand> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        UUID tenantId = TenantContextHolder.require().tenantId();
        TenantRlsSupport.apply(jdbcTemplate);
        for (AuditEventCommand event : events) {
            if (!tenantId.equals(event.tenantId())) {
                throw ForgeException.badRequest("TENANT_MISMATCH", "审计事件租户与当前上下文不一致");
            }
            append(tenantId, event);
        }
    }

    private void append(UUID tenantId, AuditEventCommand event) {
        OffsetDateTime occurredAt = event.occurredAt() == null
                ? OffsetDateTime.now(ZoneOffset.UTC) : event.occurredAt().withOffsetSameInstant(ZoneOffset.UTC);

        ChainHead head = lockChainHead(tenantId);
        long seq = head.lastSeq() + 1;
        String detailJson = writeJson(event.detail());
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("tenantId", tenantId.toString());
        canonical.put("seq", seq);
        canonical.put("occurredAt", occurredAt.toString());
        canonical.put("actorType", event.actorType());
        canonical.put("actorId", event.actorId());
        canonical.put("action", event.action());
        canonical.put("resourceType", event.resourceType());
        canonical.put("resourceId", event.resourceId());
        canonical.put("result", event.result());
        canonical.put("detail", event.detail() == null ? Map.of() : event.detail());
        String hash = Hashes.sha256Hex(head.lastHash() + Hashes.canonicalJson(canonical));

        jdbcTemplate.update("""
                INSERT INTO audit.audit_log (
                    id, tenant_id, seq, occurred_at, actor_type, actor_id, actor_name, on_behalf_of,
                    action, resource_type, resource_id, result, reason, ip, user_agent,
                    request_id, trace_id, before_digest, after_digest, detail, prev_hash, hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS inet), ?, ?, ?, ?, ?,
                        CAST(? AS jsonb), ?, ?)
                """,
                Uuid7.generate(), tenantId, seq, occurredAt,
                event.actorType(), event.actorId(), event.actorName(), event.onBehalfOf(),
                event.action(), event.resourceType(), event.resourceId(), event.result(), event.reason(),
                event.ip(), event.userAgent(), event.requestId(), event.traceId(),
                event.beforeDigest(), event.afterDigest(), detailJson, head.lastHash(), hash);

        jdbcTemplate.update("""
                UPDATE audit.chain_head
                   SET last_seq = ?, last_hash = ?, updated_at = now()
                 WHERE tenant_id = ?
                """, seq, hash, tenantId);
    }

    private ChainHead lockChainHead(UUID tenantId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT last_seq, last_hash FROM audit.chain_head WHERE tenant_id = ? FOR UPDATE", tenantId);
        if (rows.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO audit.chain_head (tenant_id, last_seq, last_hash, updated_at)
                    VALUES (?, 0, '', now())
                    ON CONFLICT (tenant_id) DO NOTHING
                    """, tenantId);
            rows = jdbcTemplate.queryForList(
                    "SELECT last_seq, last_hash FROM audit.chain_head WHERE tenant_id = ? FOR UPDATE", tenantId);
        }
        Map<String, Object> row = rows.get(0);
        return new ChainHead(((Number) row.get("last_seq")).longValue(),
                row.get("last_hash") == null ? "" : row.get("last_hash").toString());
    }

    @Transactional(readOnly = true)
    public PageResponse<AuditLogView> query(UUID tenantId, String action, String actorId, String resourceType,
                                            OffsetDateTime from, OffsetDateTime to, int pageSize, String pageToken) {
        TenantContextHolder.require();
        TenantRlsSupport.apply(jdbcTemplate);

        int limit = Math.min(Math.max(pageSize, 1), 100);
        StringBuilder sql = new StringBuilder("""
                SELECT id, seq, occurred_at, actor_type, actor_id, actor_name, on_behalf_of,
                       action, resource_type, resource_id, result, reason, host(ip) AS ip, user_agent,
                       request_id, trace_id, detail::text AS detail, prev_hash, hash
                  FROM audit.audit_log
                 WHERE tenant_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (action != null && !action.isBlank()) {
            sql.append(" AND action = ?");
            params.add(action);
        }
        if (actorId != null && !actorId.isBlank()) {
            sql.append(" AND actor_id = ?");
            params.add(actorId);
        }
        if (resourceType != null && !resourceType.isBlank()) {
            sql.append(" AND resource_type = ?");
            params.add(resourceType);
        }
        if (from != null) {
            sql.append(" AND occurred_at >= ?");
            params.add(from);
        }
        if (to != null) {
            sql.append(" AND occurred_at < ?");
            params.add(to);
        }
        Cursor cursor = decodeCursor(pageToken);
        if (cursor != null) {
            sql.append(" AND (occurred_at, id) < (?, ?)");
            params.add(cursor.occurredAt());
            params.add(cursor.id());
        }
        sql.append(" ORDER BY occurred_at DESC, id DESC LIMIT ?");
        params.add(limit);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString(), params.toArray());
        List<AuditLogView> items = rows.stream().map(this::toView).toList();
        String nextToken = rows.size() == limit ? encodeCursor(rows.get(rows.size() - 1)) : null;
        return PageResponse.of(items, nextToken);
    }

    private AuditLogView toView(Map<String, Object> row) {
        return new AuditLogView(
                String.valueOf(row.get("id")),
                ((Number) row.get("seq")).longValue(),
                toOffsetDateTime(row.get("occurred_at")),
                (String) row.get("actor_type"),
                (String) row.get("actor_id"),
                (String) row.get("actor_name"),
                (String) row.get("on_behalf_of"),
                (String) row.get("action"),
                (String) row.get("resource_type"),
                (String) row.get("resource_id"),
                (String) row.get("result"),
                (String) row.get("reason"),
                (String) row.get("ip"),
                (String) row.get("user_agent"),
                (String) row.get("request_id"),
                (String) row.get("trace_id"),
                readJson((String) row.get("detail")),
                (String) row.get("prev_hash"),
                (String) row.get("hash"));
    }

    private OffsetDateTime toOffsetDateTime(Object value) {
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant().atOffset(ZoneOffset.UTC);
        }
        if (value instanceof Instant instant) {
            return instant.atOffset(ZoneOffset.UTC);
        }
        return null;
    }

    private String encodeCursor(Map<String, Object> row) {
        OffsetDateTime occurredAt = toOffsetDateTime(row.get("occurred_at"));
        String raw = occurredAt.toInstant().toEpochMilli() + ":" + row.get("id");
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private Cursor decodeCursor(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            int separator = raw.indexOf(':');
            long epochMillis = Long.parseLong(raw.substring(0, separator));
            UUID id = UUID.fromString(raw.substring(separator + 1));
            return new Cursor(OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC), id);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest("INVALID_PAGE_TOKEN", "pageToken 不合法");
        }
    }

    private String writeJson(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail == null ? Map.of() : detail);
        } catch (Exception ex) {
            throw ForgeException.internal("AUDIT_WRITE_FAILED", "审计 detail 序列化失败", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception ex) {
            log.warn("审计 detail 解析失败，返回空对象", ex);
            return Map.of();
        }
    }

    private record ChainHead(long lastSeq, String lastHash) {
    }

    private record Cursor(OffsetDateTime occurredAt, UUID id) {
    }
}
