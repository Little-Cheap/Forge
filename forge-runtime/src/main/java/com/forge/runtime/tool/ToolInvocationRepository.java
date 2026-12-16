package com.forge.runtime.tool;

import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.db.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** rt.tool_invocation 调用审计明细；每次工具调用一条，重放按 (run_id, step_key) 幂等。 */
@Repository
public class ToolInvocationRepository {

    private static final String SELECT = """
            SELECT id, tenant_id, run_id, step_key, tool_ref, server_key, tool_name, decision,
                   approval_id, idempotency_key, status, args_digest, args_preview::text AS args_preview,
                   result_preview, result_bytes, retry_count, latency_ms, error_code, error_message,
                   requested_by, created_at, finished_at
              FROM rt.tool_invocation
            """;

    private final TenantJdbc tenantJdbc;

    public ToolInvocationRepository(TenantJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public Optional<InvocationRow> findByStepKey(TenantContext tenant, UUID runId, String stepKey) {
        return tenantJdbc.read(tenant, jdbc -> {
            try {
                return Optional.ofNullable(jdbc.queryForObject(SELECT + " WHERE run_id = ? AND step_key = ?",
                        (rs, rowNum) -> toRow(rs), runId, stepKey));
            } catch (EmptyResultDataAccessException ex) {
                return Optional.empty();
            }
        });
    }

    public InvocationRow insert(TenantContext tenant, UUID runId, String stepKey, String toolRef,
                                String serverKey, String toolName, String decision, UUID approvalId,
                                String argsDigest, String argsPreview, UUID requestedBy) {
        UUID id = Uuid7.generate();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.tool_invocation
                        (id, tenant_id, run_id, step_key, tool_ref, server_key, tool_name, decision,
                         approval_id, status, args_digest, args_preview, retry_count, requested_by,
                         created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'running', ?, ?::jsonb, 0, ?, now())
                    """, id, tenant.tenantId(), runId, stepKey, toolRef, serverKey, toolName, decision,
                    approvalId, argsDigest, argsPreview, requestedBy);
            return null;
        });
        return find(tenant, id).orElseThrow();
    }

    public void finish(TenantContext tenant, UUID id, String status, String resultPreview,
                       Integer resultBytes, int retryCount, Integer latencyMs, String errorCode,
                       String errorMessage) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.tool_invocation
                       SET status = ?, result_preview = ?, result_bytes = ?, retry_count = ?,
                           latency_ms = ?, error_code = ?, error_message = ?, finished_at = now()
                     WHERE id = ?
                    """, status, resultPreview, resultBytes, retryCount, latencyMs, errorCode,
                    errorMessage, id);
            return null;
        });
    }

    public Optional<InvocationRow> find(TenantContext tenant, UUID id) {
        return tenantJdbc.read(tenant, jdbc -> {
            try {
                return Optional.ofNullable(jdbc.queryForObject(SELECT + " WHERE id = ?",
                        (rs, rowNum) -> toRow(rs), id));
            } catch (EmptyResultDataAccessException ex) {
                return Optional.empty();
            }
        });
    }

    public List<InvocationRow> list(TenantContext tenant, String status, String toolRef, int limit,
                                    int offset) {
        StringBuilder sql = new StringBuilder(SELECT + " WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (toolRef != null && !toolRef.isBlank()) {
            sql.append(" AND tool_ref = ?");
            params.add(toolRef);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query(sql.toString(),
                (rs, rowNum) -> toRow(rs), params.toArray()));
    }

    public long count(TenantContext tenant, String status, String toolRef) {
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM rt.tool_invocation WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenant.tenantId());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (toolRef != null && !toolRef.isBlank()) {
            sql.append(" AND tool_ref = ?");
            params.add(toolRef);
        }
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(sql.toString(), Long.class,
                params.toArray()));
        return count == null ? 0 : count;
    }

    private InvocationRow toRow(ResultSet rs) throws SQLException {
        return new InvocationRow(
                rs.getObject("id", UUID.class),
                rs.getObject("run_id", UUID.class),
                rs.getString("step_key"),
                rs.getString("tool_ref"),
                rs.getString("server_key"),
                rs.getString("tool_name"),
                rs.getString("decision"),
                rs.getObject("approval_id", UUID.class),
                rs.getString("status"),
                rs.getString("args_digest"),
                rs.getString("args_preview"),
                rs.getString("result_preview"),
                rs.getObject("result_bytes", Integer.class),
                rs.getInt("retry_count"),
                rs.getObject("latency_ms", Integer.class),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getObject("requested_by", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class));
    }

    public record InvocationRow(
            UUID id, UUID runId, String stepKey, String toolRef, String serverKey, String toolName,
            String decision, UUID approvalId, String status, String argsDigest, String argsPreview,
            String resultPreview, Integer resultBytes, int retryCount, Integer latencyMs,
            String errorCode, String errorMessage, UUID requestedBy, OffsetDateTime createdAt,
            OffsetDateTime finishedAt) {
    }
}
