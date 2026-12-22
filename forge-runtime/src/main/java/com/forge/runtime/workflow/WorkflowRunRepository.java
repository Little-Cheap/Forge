package com.forge.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.db.TenantJdbc;
import com.forge.runtime.run.RunRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 工作流运行持久化：Run / Turn / Step / Checkpoint 与事件。所有访问经 TenantJdbc 设置 RLS；
 * 状态变更使用 state_version CAS，事件先落库再对外返回。
 */
@Repository
public class WorkflowRunRepository {

    private static final String RUN_COLUMNS = """
            r.id, r.tenant_id, r.workflow_id, r.workflow_version_id, r.workflow_key, r.workflow_name,
            r.workflow_version, r.status, r.trigger_type, r.trigger_key, r.idempotency_key,
            r.input::text AS input, r.output::text AS output, r.definition::text AS definition,
            r.error_code, r.error_message, r.current_step_id, r.attempt, r.max_attempts,
            r.cancel_requested, r.state_version, r.requested_by, r.created_at, r.started_at, r.ended_at,
            (SELECT count(*) FROM rt.workflow_turn t WHERE t.run_id = r.id) AS turn_count,
            (SELECT count(*) FROM rt.workflow_step s WHERE s.run_id = r.id) AS step_count
            """;

    private final TenantJdbc tenantJdbc;
    private final RunRepository runs;
    private final ObjectMapper json;

    public WorkflowRunRepository(TenantJdbc tenantJdbc, RunRepository runs, ObjectMapper json) {
        this.tenantJdbc = tenantJdbc;
        this.runs = runs;
        this.json = json;
    }

    // ---------- run ----------

    /** 幂等插入：相同 (workflow_id, trigger_key, idempotency_key) 已存在时返回 false，不覆盖已有运行。 */
    public boolean insertRun(TenantContext tenant, UUID runId, UUID workflowId, UUID workflowVersionId,
                             String workflowKey, String workflowName, int workflowVersion,
                             String triggerType, String triggerKey, String idempotencyKey,
                             String inputJson, String definitionJson, int maxAttempts,
                             UUID requestedBy) {
        return tenantJdbc.write(tenant, jdbc -> {
            int inserted = jdbc.update("""
                    INSERT INTO rt.workflow_run
                        (id, tenant_id, workflow_id, workflow_version_id, workflow_key, workflow_name,
                         workflow_version, status, trigger_type, trigger_key, idempotency_key, input,
                         definition, max_attempts, requested_by, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'queued', ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, now())
                    ON CONFLICT (tenant_id, workflow_id, trigger_key, idempotency_key)
                        WHERE idempotency_key IS NOT NULL DO NOTHING
                    """, runId, tenant.tenantId(), workflowId, workflowVersionId, workflowKey,
                    workflowName, workflowVersion, triggerType, triggerKey == null ? "" : triggerKey,
                    idempotencyKey, inputJson, definitionJson, maxAttempts, requestedBy);
            if (inserted == 0) {
                return false;
            }
            appendEvent(jdbc, tenant, runId, "workflow.run.queued",
                    Map.of("triggerType", triggerType, "triggerKey", triggerKey == null ? "" : triggerKey,
                            "workflowKey", workflowKey, "workflowVersion", workflowVersion));
            return true;
        });
    }

    public Optional<RunRow> findRun(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<RunRow> rows = jdbc.query("SELECT " + RUN_COLUMNS
                    + " FROM rt.workflow_run r WHERE r.id = ? AND r.tenant_id = ?",
                    (rs, rowNum) -> toRunRow(rs), runId, tenant.tenantId());
            return rows.stream().findFirst();
        });
    }

    public Optional<RunRow> findByIdempotency(TenantContext tenant, UUID workflowId, String triggerKey,
                                              String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        return tenantJdbc.read(tenant, jdbc -> {
            List<RunRow> rows = jdbc.query("SELECT " + RUN_COLUMNS + """
                     FROM rt.workflow_run r
                    WHERE r.tenant_id = ? AND r.workflow_id = ? AND r.trigger_key = ?
                      AND r.idempotency_key = ?
                    """, (rs, rowNum) -> toRunRow(rs), tenant.tenantId(), workflowId,
                    triggerKey == null ? "" : triggerKey, idempotencyKey);
            return rows.stream().findFirst();
        });
    }

    public List<RunRow> listRuns(TenantContext tenant, UUID workflowId, String status, int limit,
                                 int offset) {
        StringBuilder sql = new StringBuilder("SELECT " + RUN_COLUMNS
                + " FROM rt.workflow_run r WHERE r.tenant_id = ?");
        java.util.List<Object> params = new java.util.ArrayList<>();
        params.add(tenant.tenantId());
        if (workflowId != null) {
            sql.append(" AND r.workflow_id = ?");
            params.add(workflowId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND r.status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query(sql.toString(),
                (rs, rowNum) -> toRunRow(rs), params.toArray()));
    }

    public long countRuns(TenantContext tenant, UUID workflowId, String status) {
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM rt.workflow_run r WHERE r.tenant_id = ?");
        java.util.List<Object> params = new java.util.ArrayList<>();
        params.add(tenant.tenantId());
        if (workflowId != null) {
            sql.append(" AND r.workflow_id = ?");
            params.add(workflowId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND r.status = ?");
            params.add(status);
        }
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(sql.toString(), Long.class,
                params.toArray()));
        return count == null ? 0 : count;
    }

    public boolean startRun(TenantContext tenant, UUID runId) {
        return transition(tenant, runId, "queued", "running", null, null, "workflow.run.started", Map.of());
    }

    public boolean transition(TenantContext tenant, UUID runId, String from, String to,
                              String errorCode, String errorMessage, String eventType,
                              Map<String, Object> payload) {
        WorkflowRunStateMachine.requireTransition(from, to);
        return tenantJdbc.write(tenant, jdbc -> {
            Long version;
            try {
                version = jdbc.queryForObject(
                        "SELECT state_version FROM rt.workflow_run WHERE id = ? AND status = ?",
                        Long.class, runId, from);
            } catch (EmptyResultDataAccessException ex) {
                return false;
            }
            int updated = jdbc.update("""
                    UPDATE rt.workflow_run
                       SET status = ?, state_version = state_version + 1,
                           error_code = COALESCE(?, error_code),
                           error_message = COALESCE(?, error_message),
                           started_at = CASE WHEN ? = 'running' THEN COALESCE(started_at, now())
                                             ELSE started_at END,
                           ended_at = CASE WHEN ? IN ('succeeded','failed','canceled','expired')
                                           THEN now() ELSE ended_at END
                     WHERE id = ? AND status = ? AND state_version = ?
                    """, to, errorCode, errorMessage, to, to, runId, from, version);
            if (updated == 0) {
                return false;
            }
            appendEvent(jdbc, tenant, runId, eventType, payload);
            return true;
        });
    }

    public boolean finishRun(TenantContext tenant, UUID runId, String expectedStatus, String status,
                             String outputJson, String errorCode, String errorMessage,
                             String eventType, Map<String, Object> payload) {
        WorkflowRunStateMachine.requireTransition(expectedStatus, status);
        return tenantJdbc.write(tenant, jdbc -> {
            int updated = jdbc.update("""
                    UPDATE rt.workflow_run
                       SET status = ?, state_version = state_version + 1, output = ?::jsonb,
                           error_code = ?, error_message = ?, ended_at = now()
                     WHERE id = ? AND status = ?
                    """, status, outputJson, errorCode, errorMessage, runId, expectedStatus);
            if (updated == 0) {
                return false;
            }
            appendEvent(jdbc, tenant, runId, eventType, payload);
            return true;
        });
    }

    public void updateProgress(TenantContext tenant, UUID runId, String currentStepId, String outputJson) {
        tenantJdbc.write(tenant, jdbc -> {
            if (outputJson == null) {
                jdbc.update("UPDATE rt.workflow_run SET current_step_id = ? WHERE id = ?",
                        currentStepId, runId);
            } else {
                jdbc.update("""
                        UPDATE rt.workflow_run SET current_step_id = ?, output = ?::jsonb WHERE id = ?
                        """, currentStepId, outputJson, runId);
            }
            return null;
        });
    }

    public void requestCancel(TenantContext tenant, UUID runId) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("UPDATE rt.workflow_run SET cancel_requested = true WHERE id = ? AND ended_at IS NULL",
                    runId);
            appendEvent(jdbc, tenant, runId, "workflow.run.cancel_requested", Map.of());
            return null;
        });
    }

    public boolean requeue(TenantContext tenant, UUID runId, int maxAttempts) {
        return tenantJdbc.write(tenant, jdbc -> {
            int updated = jdbc.update("""
                    UPDATE rt.workflow_run
                       SET status = 'queued', state_version = state_version + 1, attempt = attempt + 1,
                           cancel_requested = false, error_code = NULL, error_message = NULL,
                           ended_at = NULL
                     WHERE id = ? AND status IN ('failed','canceled','expired') AND attempt < ?
                    """, runId, maxAttempts);
            if (updated == 0) {
                return false;
            }
            appendEvent(jdbc, tenant, runId, "workflow.run.requeued", Map.of());
            return true;
        });
    }

    // ---------- turn ----------

    public int maxTurnSeq(TenantContext tenant, UUID runId) {
        Integer max = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) FROM rt.workflow_turn WHERE run_id = ?",
                Integer.class, runId));
        return max == null ? 0 : max;
    }

    public int maxStepSeq(TenantContext tenant, UUID runId) {
        Integer max = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) FROM rt.workflow_step WHERE run_id = ?",
                Integer.class, runId));
        return max == null ? 0 : max;
    }

    public UUID insertTurn(TenantContext tenant, UUID runId, int seq, String nodeId, String nodeType,
                           String inputJson) {
        UUID turnId = Uuid7.generate();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.workflow_turn
                        (id, tenant_id, run_id, seq, node_id, node_type, status, input)
                    VALUES (?, ?, ?, ?, ?, ?, 'running', ?::jsonb)
                    """, turnId, tenant.tenantId(), runId, seq, nodeId, nodeType, inputJson);
            return null;
        });
        return turnId;
    }

    public void updateTurnStatus(TenantContext tenant, UUID turnId, String status) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("UPDATE rt.workflow_turn SET status = ? WHERE id = ?", status, turnId);
            return null;
        });
    }

    public void finishTurn(TenantContext tenant, UUID turnId, String status, String outputJson,
                           String error) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.workflow_turn
                       SET status = ?, output = COALESCE(?::jsonb, output), error = ?, ended_at = now()
                     WHERE id = ?
                    """, status, outputJson, error, turnId);
            return null;
        });
    }

    // ---------- step ----------

    public UUID insertStep(TenantContext tenant, UUID runId, UUID turnId, int turnSeq, int seq,
                           String stepKey, String nodeId, String type, String status, int attempt,
                           String inputJson) {
        UUID stepId = Uuid7.generate();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.workflow_step
                        (id, tenant_id, run_id, turn_id, turn_seq, seq, step_key, node_id, type,
                         status, attempt, input)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    """, stepId, tenant.tenantId(), runId, turnId, turnSeq, seq, stepKey, nodeId,
                    type, status, attempt, inputJson);
            return null;
        });
        return stepId;
    }

    public void updateStepStatus(TenantContext tenant, UUID runId, String stepKey, String status) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("UPDATE rt.workflow_step SET status = ? WHERE run_id = ? AND step_key = ?",
                    status, runId, stepKey);
            return null;
        });
    }

    public void finishStep(TenantContext tenant, UUID runId, String stepKey, String status,
                           String outputJson, String error, Integer latencyMs) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.workflow_step
                       SET status = ?, output = COALESCE(?::jsonb, output), error = ?,
                           latency_ms = ?, ended_at = now()
                     WHERE run_id = ? AND step_key = ?
                    """, status, outputJson, error, latencyMs, runId, stepKey);
            return null;
        });
    }

    public List<TurnRow> listTurns(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, seq, node_id, node_type, status, input::text AS input, output::text AS output,
                       error, started_at, ended_at
                  FROM rt.workflow_turn WHERE run_id = ? ORDER BY seq
                """, (rs, rowNum) -> new TurnRow(
                rs.getObject("id", UUID.class), rs.getInt("seq"), rs.getString("node_id"),
                rs.getString("node_type"), rs.getString("status"), rs.getString("input"),
                rs.getString("output"), rs.getString("error"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class)), runId));
    }

    public List<StepRow> listSteps(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, turn_seq, seq, step_key, node_id, type, status, attempt,
                       input::text AS input, output::text AS output, error, latency_ms,
                       started_at, ended_at
                  FROM rt.workflow_step WHERE run_id = ? ORDER BY turn_seq, seq
                """, (rs, rowNum) -> new StepRow(
                rs.getObject("id", UUID.class), rs.getInt("turn_seq"), rs.getInt("seq"),
                rs.getString("step_key"), rs.getString("node_id"), rs.getString("type"),
                rs.getString("status"), rs.getInt("attempt"), rs.getString("input"),
                rs.getString("output"), rs.getString("error"),
                rs.getObject("latency_ms", Integer.class),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class)), runId));
    }

    // ---------- checkpoint ----------

    public void saveCheckpoint(TenantContext tenant, UUID runId, String stateJson, long stateVersion) {
        tenantJdbc.write(tenant, jdbc -> {
            Long seq = jdbc.queryForObject(
                    "SELECT COALESCE(max(seq), 0) + 1 FROM rt.workflow_checkpoint WHERE run_id = ?",
                    Long.class, runId);
            jdbc.update("""
                    INSERT INTO rt.workflow_checkpoint
                        (id, tenant_id, run_id, seq, state, state_version, created_at)
                    VALUES (?, ?, ?, ?, ?::jsonb, ?, now())
                    """, Uuid7.generate(), tenant.tenantId(), runId, seq, stateJson, stateVersion);
            return null;
        });
    }

    public Optional<CheckpointRow> latestCheckpoint(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<CheckpointRow> rows = jdbc.query("""
                    SELECT seq, state::text AS state, state_version, created_at
                      FROM rt.workflow_checkpoint WHERE run_id = ? ORDER BY seq DESC LIMIT 1
                    """, (rs, rowNum) -> new CheckpointRow(
                    rs.getLong("seq"), rs.getString("state"), rs.getLong("state_version"),
                    rs.getObject("created_at", OffsetDateTime.class)), runId);
            return rows.stream().findFirst();
        });
    }

    public List<CheckpointRow> listCheckpoints(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT seq, state::text AS state, state_version, created_at
                  FROM rt.workflow_checkpoint WHERE run_id = ? ORDER BY seq DESC LIMIT 20
                """, (rs, rowNum) -> new CheckpointRow(
                rs.getLong("seq"), rs.getString("state"), rs.getLong("state_version"),
                rs.getObject("created_at", OffsetDateTime.class)), runId));
    }

    // ---------- events（复用 rt.run_event，run_id 无外键） ----------

    public List<RunRepository.EventRow> listEvents(TenantContext tenant, UUID runId) {
        return runs.listEvents(tenant, runId);
    }

    public void appendEvent(TenantContext tenant, UUID runId, String type, Map<String, Object> payload) {
        tenantJdbc.write(tenant, jdbc -> {
            appendEvent(jdbc, tenant, runId, type, payload);
            return null;
        });
    }

    private void appendEvent(JdbcTemplate jdbc, TenantContext tenant, UUID runId, String type,
                             Map<String, Object> payload) {
        Long seq = jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) + 1 FROM rt.run_event WHERE run_id = ?", Long.class, runId);
        Map<String, Object> safe = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        safe.put("tenantId", tenant.tenantId().toString());
        jdbc.update("""
                INSERT INTO rt.run_event (id, tenant_id, run_id, seq, type, payload, created_at)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, now())
                """, Uuid7.generate(), tenant.tenantId(), runId, seq, type, write(safe));
    }

    private RunRow toRunRow(ResultSet rs) throws SQLException {
        return new RunRow(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("workflow_id", UUID.class),
                rs.getObject("workflow_version_id", UUID.class),
                rs.getString("workflow_key"),
                rs.getString("workflow_name"),
                rs.getInt("workflow_version"),
                rs.getString("status"),
                rs.getString("trigger_type"),
                rs.getString("trigger_key"),
                rs.getString("idempotency_key"),
                rs.getString("input"),
                rs.getString("output"),
                rs.getString("definition"),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getString("current_step_id"),
                rs.getInt("attempt"),
                rs.getInt("max_attempts"),
                rs.getBoolean("cancel_requested"),
                rs.getLong("state_version"),
                rs.getObject("requested_by", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class),
                rs.getInt("turn_count"),
                rs.getInt("step_count"));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("工作流事件序列化失败", ex);
        }
    }

    public record RunRow(
            UUID id, UUID tenantId, UUID workflowId, UUID workflowVersionId, String workflowKey,
            String workflowName, int workflowVersion, String status, String triggerType,
            String triggerKey, String idempotencyKey, String input, String output, String definition,
            String errorCode, String errorMessage, String currentStepId, int attempt, int maxAttempts,
            boolean cancelRequested, long stateVersion, UUID requestedBy, OffsetDateTime createdAt,
            OffsetDateTime startedAt, OffsetDateTime endedAt, int turnCount, int stepCount) {
    }

    public record TurnRow(
            UUID id, int seq, String nodeId, String nodeType, String status, String input,
            String output, String error, OffsetDateTime startedAt, OffsetDateTime endedAt) {
    }

    public record StepRow(
            UUID id, int turnSeq, int seq, String stepKey, String nodeId, String type, String status,
            int attempt, String input, String output, String error, Integer latencyMs,
            OffsetDateTime startedAt, OffsetDateTime endedAt) {
    }

    public record CheckpointRow(long seq, String state, long stateVersion, OffsetDateTime createdAt) {
    }
}
