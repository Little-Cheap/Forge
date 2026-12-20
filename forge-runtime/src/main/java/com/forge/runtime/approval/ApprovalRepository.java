package com.forge.runtime.approval;

import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.db.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** rt.approval / rt.approval_decision 持久化，决策在单事务内以行锁完成。 */
@Repository
public class ApprovalRepository {

    private final TenantJdbc tenantJdbc;

    public ApprovalRepository(TenantJdbc tenantJdbc) {
        this.tenantJdbc = tenantJdbc;
    }

    public void insert(TenantContext tenant, UUID id, UUID runId, String toolCallId, String toolRef,
                       String argsDigest, String argsPreview, String riskLevel, int required,
                       List<String> approverRoles, UUID requestedBy, OffsetDateTime expiresAt,
                       String serverKey, String toolName, UUID agentId, UUID teamId,
                       String constraints, String targetType) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.approval
                        (id, tenant_id, run_id, tool_call_id, tool_ref, args_digest, args_preview,
                         risk_level, status, required_approvals, approved_count, approver_roles,
                         requested_by, expires_at, server_key, tool_name, agent_id, team_id,
                         constraints, target_type, requested_at, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'pending', ?, 0, ?, ?, ?, ?, ?, ?::uuid,
                            ?::uuid, ?::jsonb, ?, now(), now())
                    """, id, tenant.tenantId(), runId, toolCallId, toolRef, argsDigest, argsPreview,
                    riskLevel, required, approverRoles.toArray(new String[0]), requestedBy, expiresAt,
                    serverKey, toolName, agentId, teamId, constraints,
                    targetType == null ? "run" : targetType);
            return null;
        });
    }

    public Optional<ApprovalRow> find(TenantContext tenant, UUID id) {
        return tenantJdbc.read(tenant, jdbc -> {
            try {
                ApprovalRow row = jdbc.queryForObject("""
                        SELECT id, run_id, tool_call_id, tool_ref, args_digest, args_preview::text AS args_preview,
                               risk_level, status, required_approvals, approved_count, approver_roles,
                               requested_by, decided_by, expires_at, decided_at, comment,
                               server_key, tool_name, agent_id, team_id, constraints::text AS constraints,
                               target_type, created_at
                          FROM rt.approval WHERE id = ?
                        """, (rs, rowNum) -> toRow(rs), id);
                return Optional.ofNullable(row);
            } catch (EmptyResultDataAccessException ex) {
                return Optional.empty();
            }
        });
    }

    public List<ApprovalRow> list(TenantContext tenant, String status, int limit, int offset) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, run_id, tool_call_id, tool_ref, args_digest, args_preview::text AS args_preview,
                       risk_level, status, required_approvals, approved_count, approver_roles,
                       requested_by, decided_by, expires_at, decided_at, comment,
                       server_key, tool_name, agent_id, team_id, constraints::text AS constraints,
                       target_type, created_at
                  FROM rt.approval WHERE 1 = 1
                """);
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query(sql.toString(),
                (rs, rowNum) -> toRow(rs), params.toArray()));
    }

    public long count(TenantContext tenant, String status) {
        Long count = tenantJdbc.read(tenant, jdbc -> {
            if (status == null || status.isBlank()) {
                return jdbc.queryForObject("SELECT count(*) FROM rt.approval", Long.class);
            }
            return jdbc.queryForObject("SELECT count(*) FROM rt.approval WHERE status = ?",
                    Long.class, status);
        });
        return count == null ? 0 : count;
    }

    public List<DecisionRow> decisions(TenantContext tenant, UUID approvalId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, approval_id, approver_id, decision, comment, created_at
                  FROM rt.approval_decision WHERE approval_id = ? ORDER BY created_at
                """, (rs, rowNum) -> new DecisionRow(
                rs.getObject("id", UUID.class), rs.getObject("approval_id", UUID.class),
                rs.getObject("approver_id", UUID.class), rs.getString("decision"),
                rs.getString("comment"), rs.getObject("created_at", OffsetDateTime.class)), approvalId));
    }

    public DecisionResult decide(TenantContext tenant, UUID approvalId, UUID approverId,
                                 String decision, String comment) {
        return tenantJdbc.write(tenant, jdbc -> {
            ApprovalRow row;
            try {
                row = jdbc.queryForObject("""
                        SELECT id, run_id, tool_call_id, tool_ref, args_digest, args_preview::text AS args_preview,
                               risk_level, status, required_approvals, approved_count, approver_roles,
                               requested_by, decided_by, expires_at, decided_at, comment,
                               server_key, tool_name, agent_id, team_id, constraints::text AS constraints,
                               target_type, created_at
                          FROM rt.approval WHERE id = ? FOR UPDATE
                        """, (rs, rowNum) -> toRow(rs), approvalId);
            } catch (EmptyResultDataAccessException ex) {
                return new DecisionResult("not_found", null, 0);
            }
            if (!"pending".equals(row.status())) {
                return new DecisionResult("not_pending", row.status(), row.approvedCount());
            }
            if (row.expiresAt().isBefore(OffsetDateTime.now(java.time.ZoneOffset.UTC))) {
                jdbc.update("UPDATE rt.approval SET status = 'expired', decided_at = now() WHERE id = ?",
                        approvalId);
                return new DecisionResult("expired", "expired", row.approvedCount());
            }
            try {
                jdbc.update("""
                        INSERT INTO rt.approval_decision
                            (id, approval_id, tenant_id, approver_id, decision, comment)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """, Uuid7.generate(), approvalId, tenant.tenantId(), approverId,
                        "REJECT".equalsIgnoreCase(decision) ? "rejected" : "approved", comment);
            } catch (DuplicateKeyException ex) {
                return new DecisionResult("duplicate", row.status(), row.approvedCount());
            }
            if ("REJECT".equalsIgnoreCase(decision)) {
                jdbc.update("""
                        UPDATE rt.approval
                           SET status = 'rejected', decided_by = ?, decided_at = now(), comment = ?
                         WHERE id = ?
                        """, approverId, comment, approvalId);
                return new DecisionResult("rejected", "rejected", row.approvedCount());
            }
            int approved = row.approvedCount() + 1;
            if (approved >= row.requiredApprovals()) {
                jdbc.update("""
                        UPDATE rt.approval
                           SET status = 'approved', approved_count = ?, decided_by = ?,
                               decided_at = now(), comment = ?
                         WHERE id = ?
                        """, approved, approverId, comment, approvalId);
                return new DecisionResult("approved", "approved", approved);
            }
            jdbc.update("UPDATE rt.approval SET approved_count = ? WHERE id = ?", approved, approvalId);
            return new DecisionResult("pending", "pending", approved);
        });
    }

    /** 工作流运行取消时，把该运行下仍待审批的审批单置为 expired，避免审批人继续处理已取消运行。 */
    public int expirePendingForRun(TenantContext tenant, UUID runId) {
        return tenantJdbc.write(tenant, jdbc -> jdbc.update("""
                UPDATE rt.approval
                   SET status = 'expired', decided_at = now(), comment = COALESCE(comment, '运行已取消')
                 WHERE run_id = ? AND status = 'pending' AND target_type = 'workflow'
                """, runId));
    }

    public void markExpired(TenantContext tenant, UUID approvalId) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.approval SET status = 'expired', decided_at = now()
                     WHERE id = ? AND status = 'pending'
                    """, approvalId);
            return null;
        });
    }

    private ApprovalRow toRow(ResultSet rs) throws SQLException {
        return new ApprovalRow(
                rs.getObject("id", UUID.class),
                rs.getObject("run_id", UUID.class),
                rs.getString("tool_call_id"),
                rs.getString("tool_ref"),
                rs.getString("args_digest"),
                rs.getString("args_preview"),
                rs.getString("risk_level"),
                rs.getString("status"),
                rs.getInt("required_approvals"),
                rs.getInt("approved_count"),
                (String[]) rs.getArray("approver_roles").getArray(),
                rs.getObject("requested_by", UUID.class),
                rs.getObject("decided_by", UUID.class),
                rs.getObject("expires_at", OffsetDateTime.class),
                rs.getObject("decided_at", OffsetDateTime.class),
                rs.getString("comment"),
                rs.getString("server_key"),
                rs.getString("tool_name"),
                rs.getObject("agent_id", UUID.class),
                rs.getObject("team_id", UUID.class),
                rs.getString("constraints"),
                rs.getString("target_type"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    public record ApprovalRow(
            UUID id, UUID runId, String toolCallId, String toolRef, String argsDigest,
            String argsPreview, String riskLevel, String status, int requiredApprovals,
            int approvedCount, String[] approverRoles, UUID requestedBy, UUID decidedBy,
            OffsetDateTime expiresAt, OffsetDateTime decidedAt, String comment, String serverKey,
            String toolName, UUID agentId, UUID teamId, String constraints, String targetType,
            OffsetDateTime createdAt) {
    }

    public record DecisionRow(UUID id, UUID approvalId, UUID approverId, String decision,
                              String comment, OffsetDateTime createdAt) {
    }

    public record DecisionResult(String result, String status, int approvedCount) {
    }
}
