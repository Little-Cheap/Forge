package com.forge.runtime.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.id.Uuid7;
import com.forge.common.tenant.TenantContext;
import com.forge.runtime.db.TenantJdbc;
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
 * Run 编排持久化：状态 CAS、事件、Turn/Step、检查点。所有访问都经 TenantJdbc 设置 RLS，
 * 事件先落库再对外返回，保证断线与续跑可回放。
 */
@Repository
public class RunRepository {

    private static final String RUN_COLUMNS = """
            id, tenant_id, session_id, agent_version_id, agent_id, team_id, trigger, mode, status,
            input::text AS input, output::text AS output, definition::text AS definition,
            mock, error_code, error_message, token_in, token_out, total_tokens, attempt, max_attempts,
            cancel_requested, created_at, started_at, ended_at
            """;

    private final TenantJdbc tenantJdbc;
    private final ObjectMapper json;

    public RunRepository(TenantJdbc tenantJdbc, ObjectMapper json) {
        this.tenantJdbc = tenantJdbc;
        this.json = json;
    }

    public void insertSession(TenantContext tenant, UUID sessionId, UUID userId, UUID agentId,
                              UUID agentVersionId, String title) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.session
                        (id, tenant_id, user_id, agent_id, agent_version_id, channel, title, status)
                    VALUES (?, ?, ?, ?, ?, 'console', ?, 'active')
                    """, sessionId, tenant.tenantId(), userId, agentId, agentVersionId, title);
            return null;
        });
    }

    public void insertRun(TenantContext tenant, UUID runId, UUID sessionId, UUID agentId,
                          UUID agentVersionId, UUID teamId, String mode, String inputJson,
                          String definitionJson, int maxAttempts) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.run
                        (id, tenant_id, session_id, agent_version_id, agent_id, team_id, trigger, mode,
                         status, input, definition, max_attempts, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'console', ?, 'queued', ?::jsonb, ?::jsonb, ?, now())
                    """, runId, tenant.tenantId(), sessionId, agentVersionId, agentId, teamId, mode,
                    inputJson, definitionJson, maxAttempts);
            appendEvent(jdbc, tenant, runId, "run.queued",
                    Map.of("mode", mode, "teamId", teamId == null ? "" : teamId.toString(),
                            "agentId", agentId == null ? "" : agentId.toString()));
            return null;
        });
    }

    public Optional<RunRow> findRun(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<RunRow> rows = jdbc.query("SELECT " + RUN_COLUMNS
                    + " FROM rt.run WHERE id = ? AND tenant_id = ?",
                    (rs, rowNum) -> toRow(rs), runId, tenant.tenantId());
            return rows.stream().findFirst();
        });
    }

    public List<RunRow> listRuns(TenantContext tenant, String status, UUID teamId, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT " + RUN_COLUMNS + " FROM rt.run WHERE tenant_id = ?");
        java.util.List<Object> params = new java.util.ArrayList<>();
        params.add(tenant.tenantId());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (teamId != null) {
            sql.append(" AND team_id = ?");
            params.add(teamId);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return tenantJdbc.read(tenant, jdbc -> jdbc.query(sql.toString(),
                (rs, rowNum) -> toRow(rs), params.toArray()));
    }

    public long countRuns(TenantContext tenant, String status, UUID teamId) {
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM rt.run WHERE tenant_id = ?");
        java.util.List<Object> params = new java.util.ArrayList<>();
        params.add(tenant.tenantId());
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        if (teamId != null) {
            sql.append(" AND team_id = ?");
            params.add(teamId);
        }
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(sql.toString(), Long.class,
                params.toArray()));
        return count == null ? 0 : count;
    }

    public long countCreatedToday(TenantContext tenant) {
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject("""
                SELECT count(*) FROM rt.run
                 WHERE tenant_id = ? AND created_at >= date_trunc('day', now())
                """, Long.class, tenant.tenantId()));
        return count == null ? 0 : count;
    }

    /** queued -> running；若已被取消或其它 worker 抢占，返回 false。 */
    public boolean startRun(TenantContext tenant, UUID runId) {
        return transition(tenant, runId, "queued", "running", null, null, "run.started", Map.of());
    }

    public boolean transition(TenantContext tenant, UUID runId, String from, String to,
                              String errorCode, String errorMessage, String eventType,
                              Map<String, Object> payload) {
        RunStateMachine.requireTransition(from, to);
        return tenantJdbc.write(tenant, jdbc -> {
            Long version;
            try {
                version = jdbc.queryForObject("SELECT state_version FROM rt.run WHERE id = ? AND status = ?",
                        Long.class, runId, from);
            } catch (EmptyResultDataAccessException ex) {
                return false;
            }
            int updated = jdbc.update("""
                    UPDATE rt.run
                       SET status = ?, state_version = state_version + 1,
                           error_code = ?, error_message = ?,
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

    public void finishRun(TenantContext tenant, UUID runId, String status, String outputJson,
                          String errorCode, String errorMessage, Map<String, Object> eventPayload) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.run
                       SET status = ?, state_version = state_version + 1,
                           output = ?::jsonb, error_code = ?, error_message = ?, ended_at = now()
                     WHERE id = ? AND status = 'running'
                    """, status, outputJson, errorCode, errorMessage, runId);
            appendEvent(jdbc, tenant, runId,
                    "succeeded".equals(status) ? "run.completed" : "run.failed",
                    eventPayload);
            return null;
        });
    }

    public void updateProgress(TenantContext tenant, UUID runId, long tokenIn, long tokenOut,
                               boolean mock) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.run
                       SET token_in = token_in + ?, token_out = token_out + ?,
                           total_tokens = total_tokens + ?, mock = (mock OR ?)
                     WHERE id = ?
                    """, tokenIn, tokenOut, tokenIn + tokenOut, mock, runId);
            return null;
        });
    }

    public void requestCancel(TenantContext tenant, UUID runId) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("UPDATE rt.run SET cancel_requested = true WHERE id = ? AND ended_at IS NULL", runId);
            appendEvent(jdbc, tenant, runId, "run.cancel_requested", Map.of());
            return null;
        });
    }

    public boolean isCancelRequested(TenantContext tenant, UUID runId) {
        Boolean requested = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT cancel_requested FROM rt.run WHERE id = ?", Boolean.class, runId));
        return Boolean.TRUE.equals(requested);
    }

    public boolean requeue(TenantContext tenant, UUID runId, int maxAttempts) {
        return tenantJdbc.write(tenant, jdbc -> {
            int updated = jdbc.update("""
                    UPDATE rt.run
                       SET status = 'queued', state_version = state_version + 1, attempt = attempt + 1,
                           cancel_requested = false, error_code = NULL, error_message = NULL,
                           ended_at = NULL
                     WHERE id = ? AND status IN ('failed','canceled','expired') AND attempt < ?
                    """, runId, maxAttempts);
            if (updated == 0) {
                return false;
            }
            appendEvent(jdbc, tenant, runId, "run.requeued", Map.of("attempt", "next"));
            return true;
        });
    }

    public UUID insertTurn(TenantContext tenant, UUID runId, int seq, String agentId, String agentName,
                           String input) {
        UUID turnId = Uuid7.generate();
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.run_turn
                        (id, tenant_id, run_id, seq, status, agent_id, agent_name, input)
                    VALUES (?, ?, ?, ?, 'running', ?::uuid, ?, ?)
                    """, turnId, tenant.tenantId(), runId, seq,
                    agentId == null ? null : UUID.fromString(agentId), agentName, input);
            return null;
        });
        return turnId;
    }

    public void finishTurn(TenantContext tenant, UUID turnId, String status, String output, String error) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.run_turn SET status = ?, output = ?, error = ?, ended_at = now()
                     WHERE id = ?
                    """, status, output, error, turnId);
            return null;
        });
    }

    public void upsertStep(TenantContext tenant, UUID runId, UUID turnId, int turnSeq, int seq,
                           String stepKey, String type, String agentId, String agentName,
                           String status, int attempt, String inputJson, String outputJson,
                           String error, long tokenIn, long tokenOut, Integer latencyMs) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    INSERT INTO rt.run_step
                        (id, tenant_id, run_id, turn_id, turn_seq, seq, step_key, type, agent_id,
                         agent_name, status, attempt, input, output, error, token_in, token_out,
                         latency_ms, started_at, ended_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::uuid, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?,
                            now(), now())
                    ON CONFLICT (run_id, step_key) DO UPDATE
                       SET status = EXCLUDED.status, attempt = EXCLUDED.attempt,
                           input = EXCLUDED.input, output = EXCLUDED.output, error = EXCLUDED.error,
                           token_in = EXCLUDED.token_in, token_out = EXCLUDED.token_out,
                           latency_ms = EXCLUDED.latency_ms, ended_at = now()
                    """, Uuid7.generate(), tenant.tenantId(), runId, turnId, turnSeq, seq, stepKey,
                    type, agentId, agentName, status, attempt, inputJson, outputJson, error,
                    tokenIn, tokenOut, latencyMs);
            return null;
        });
    }

    public void markStepResumed(TenantContext tenant, UUID runId, String stepKey, String outputJson) {
        tenantJdbc.write(tenant, jdbc -> {
            jdbc.update("""
                    UPDATE rt.run_step
                       SET status = 'succeeded', output = ?::jsonb, error = NULL, ended_at = now()
                     WHERE run_id = ? AND step_key = ?
                    """, outputJson, runId, stepKey);
            return null;
        });
    }

    public void saveCheckpoint(TenantContext tenant, UUID runId, String stateJson, long stateVersion) {
        tenantJdbc.write(tenant, jdbc -> {
            Long seq = jdbc.queryForObject(
                    "SELECT COALESCE(max(seq), 0) + 1 FROM rt.run_checkpoint WHERE run_id = ?",
                    Long.class, runId);
            jdbc.update("""
                    INSERT INTO rt.run_checkpoint
                        (id, run_id, tenant_id, seq, state, state_version, created_at)
                    VALUES (?, ?, ?, ?, ?::jsonb, ?, now())
                    """, Uuid7.generate(), runId, tenant.tenantId(), seq, stateJson, stateVersion);
            return null;
        });
    }

    public Optional<CheckpointRow> latestCheckpoint(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> {
            List<CheckpointRow> rows = jdbc.query("""
                    SELECT seq, state::text AS state, state_version, created_at
                      FROM rt.run_checkpoint WHERE run_id = ? ORDER BY seq DESC LIMIT 1
                    """, (rs, rowNum) -> new CheckpointRow(
                    rs.getLong("seq"), rs.getString("state"),
                    rs.getLong("state_version"),
                    rs.getObject("created_at", OffsetDateTime.class)), runId);
            return rows.stream().findFirst();
        });
    }

    public List<CheckpointRow> listCheckpoints(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT seq, state::text AS state, state_version, created_at
                  FROM rt.run_checkpoint WHERE run_id = ? ORDER BY seq DESC LIMIT 20
                """, (rs, rowNum) -> new CheckpointRow(
                rs.getLong("seq"), rs.getString("state"),
                rs.getLong("state_version"),
                rs.getObject("created_at", OffsetDateTime.class)), runId));
    }

    public List<TurnRow> listTurns(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, seq, status, agent_id, agent_name, input, output, error, started_at, ended_at
                  FROM rt.run_turn WHERE run_id = ? ORDER BY seq
                """, (rs, rowNum) -> new TurnRow(
                rs.getObject("id", UUID.class), rs.getInt("seq"), rs.getString("status"),
                value(rs.getObject("agent_id")), rs.getString("agent_name"), rs.getString("input"),
                rs.getString("output"), rs.getString("error"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class)), runId));
    }

    public List<StepRow> listSteps(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, turn_seq, seq, step_key, type, agent_id, agent_name, status, attempt,
                       input::text AS input, output::text AS output, error, token_in, token_out,
                       latency_ms, started_at, ended_at
                  FROM rt.run_step WHERE run_id = ? ORDER BY turn_seq, seq
                """, (rs, rowNum) -> new StepRow(
                rs.getObject("id", UUID.class), rs.getInt("turn_seq"), rs.getInt("seq"),
                rs.getString("step_key"), rs.getString("type"), value(rs.getObject("agent_id")),
                rs.getString("agent_name"), rs.getString("status"), rs.getInt("attempt"),
                rs.getString("input"), rs.getString("output"), rs.getString("error"),
                rs.getLong("token_in"), rs.getLong("token_out"),
                rs.getObject("latency_ms", Integer.class),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class)), runId));
    }

    public List<EventRow> listEvents(TenantContext tenant, UUID runId) {
        return tenantJdbc.read(tenant, jdbc -> jdbc.query("""
                SELECT id, seq, type, payload::text AS payload, created_at
                  FROM rt.run_event WHERE run_id = ? ORDER BY seq
                """, (rs, rowNum) -> new EventRow(
                rs.getObject("id", UUID.class), rs.getLong("seq"), rs.getString("type"),
                rs.getString("payload"), rs.getObject("created_at", OffsetDateTime.class)), runId));
    }

    public void appendRunEvent(TenantContext tenant, UUID runId, String type,
                               Map<String, Object> payload) {
        tenantJdbc.write(tenant, jdbc -> {
            appendEvent(jdbc, tenant, runId, type, payload);
            return null;
        });
    }

    public long stateVersion(TenantContext tenant, UUID runId) {
        Long version = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT state_version FROM rt.run WHERE id = ?", Long.class, runId));
        return version == null ? 0 : version;
    }

    public int countTurns(TenantContext tenant, UUID runId) {
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM rt.run_turn WHERE run_id = ?", Long.class, runId));
        return count == null ? 0 : count.intValue();
    }

    public int countSteps(TenantContext tenant, UUID runId) {
        Long count = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT count(*) FROM rt.run_step WHERE run_id = ?", Long.class, runId));
        return count == null ? 0 : count.intValue();
    }

    public int maxTurnSeq(TenantContext tenant, UUID runId) {
        Integer seq = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) FROM rt.run_turn WHERE run_id = ?", Integer.class, runId));
        return seq == null ? 0 : seq;
    }

    public int maxStepSeq(TenantContext tenant, UUID runId) {
        Integer seq = tenantJdbc.read(tenant, jdbc -> jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) FROM rt.run_step WHERE run_id = ?", Integer.class, runId));
        return seq == null ? 0 : seq;
    }

    private void appendEvent(JdbcTemplate jdbc, TenantContext tenant, UUID runId, String type,
                             Map<String, Object> payload) {
        Long seq = jdbc.queryForObject(
                "SELECT COALESCE(max(seq), 0) + 1 FROM rt.run_event WHERE run_id = ?", Long.class, runId);
        Map<String, Object> safe = payload == null ? Map.of() : new LinkedHashMap<>(payload);
        safe.put("tenantId", tenant.tenantId().toString());
        jdbc.update("""
                INSERT INTO rt.run_event (id, tenant_id, run_id, seq, type, payload, created_at)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, now())
                """, Uuid7.generate(), tenant.tenantId(), runId, seq, type, write(safe));
    }

    private RunRow toRow(ResultSet rs) throws SQLException {
        return new RunRow(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("session_id", UUID.class),
                rs.getObject("agent_version_id", UUID.class),
                value(rs.getObject("agent_id")),
                value(rs.getObject("team_id")),
                rs.getString("trigger"),
                rs.getString("mode"),
                rs.getString("status"),
                rs.getString("input"),
                rs.getString("output"),
                rs.getString("definition"),
                rs.getBoolean("mock"),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getLong("token_in"),
                rs.getLong("token_out"),
                rs.getLong("total_tokens"),
                rs.getInt("attempt"),
                rs.getInt("max_attempts"),
                rs.getBoolean("cancel_requested"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("运行数据序列化失败", ex);
        }
    }

    private static String value(Object value) {
        return value == null ? null : value.toString();
    }

    public record RunRow(
            UUID id, UUID tenantId, UUID sessionId, UUID agentVersionId, String agentId,
            String teamId, String trigger, String mode, String status, String input,
            String output, String definition, boolean mock, String errorCode, String errorMessage,
            long tokenIn, long tokenOut, long totalTokens, int attempt, int maxAttempts,
            boolean cancelRequested, OffsetDateTime createdAt, OffsetDateTime startedAt,
            OffsetDateTime endedAt) {
    }

    public record TurnRow(UUID id, int seq, String status, String agentId, String agentName,
                          String input, String output, String error, OffsetDateTime startedAt,
                          OffsetDateTime endedAt) {
    }

    public record StepRow(UUID id, int turnSeq, int seq, String stepKey, String type, String agentId,
                          String agentName, String status, int attempt, String input, String output,
                          String error, long tokenIn, long tokenOut, Integer latencyMs,
                          OffsetDateTime startedAt, OffsetDateTime endedAt) {
    }

    public record EventRow(UUID id, long seq, String type, String payload, OffsetDateTime createdAt) {
    }

    public record CheckpointRow(long seq, String state, long stateVersion, OffsetDateTime createdAt) {
    }
}
