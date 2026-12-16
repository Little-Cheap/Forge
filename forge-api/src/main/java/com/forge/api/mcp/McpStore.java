package com.forge.api.mcp;

import com.forge.common.db.TenantRlsSupport;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * MCP 控制面持久化。所有方法必须在事务内调用，并通过 RLS 设置租户；
 * 凭据只存密文与指纹，查询接口不返回 ciphertext。
 */
@Repository
public class McpStore {

    private static final String SERVER_SELECT = """
            SELECT s.id, s.tenant_id, s.key, s.name, s.transport, s.endpoint, s.auth_type,
                   s.secret_ref, s.auth_config::text AS auth_config, s.risk_level, s.status,
                   s.allowed_hosts, s.limits::text AS limits, s.health::text AS health,
                   s.last_tested_at, s.last_error, s.created_at, s.updated_at,
                   (SELECT count(*) FROM cp.mcp_tool t WHERE t.server_id = s.id) AS tool_count
              FROM cp.mcp_server s
            """;

    private static final RowMapper<ServerRow> SERVER_MAPPER = (rs, rowNum) -> new ServerRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("key"),
            rs.getString("name"),
            rs.getString("transport"),
            rs.getString("endpoint"),
            rs.getString("auth_type"),
            rs.getString("secret_ref"),
            rs.getString("auth_config"),
            rs.getString("risk_level"),
            rs.getString("status"),
            (String[]) rs.getArray("allowed_hosts").getArray(),
            rs.getString("limits"),
            rs.getString("health"),
            rs.getObject("last_tested_at", OffsetDateTime.class),
            rs.getString("last_error"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class),
            rs.getLong("tool_count"));

    private static final RowMapper<ToolRow> TOOL_MAPPER = (rs, rowNum) -> new ToolRow(
            rs.getObject("id", UUID.class),
            rs.getObject("server_id", UUID.class),
            rs.getString("server_key"),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("input_schema"),
            rs.getString("output_schema"),
            rs.getString("risk_level"),
            rs.getString("default_policy"),
            rs.getString("schema_hash"),
            rs.getString("schema_warnings"),
            rs.getBoolean("enabled"),
            rs.getObject("created_at", OffsetDateTime.class));

    private static final RowMapper<PolicyRow> POLICY_MAPPER = (rs, rowNum) -> new PolicyRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("subject_type"),
            rs.getString("subject_id"),
            rs.getString("tool_ref"),
            rs.getString("decision"),
            rs.getString("constraints"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<CredentialRow> CREDENTIAL_MAPPER = (rs, rowNum) ->
            new CredentialRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("tenant_id", UUID.class),
                    rs.getString("name"),
                    rs.getString("type"),
                    rs.getBytes("ciphertext"),
                    rs.getString("fingerprint"),
                    rs.getObject("rotation_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public McpStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ServerRow> listServers() {
        rls();
        return jdbc.query(SERVER_SELECT + " ORDER BY s.created_at DESC, s.key", SERVER_MAPPER);
    }

    public ServerRow findServer(UUID id) {
        rls();
        return one(SERVER_SELECT + " WHERE s.id = ?", SERVER_MAPPER, id);
    }

    public ServerRow findServerByKey(String key) {
        rls();
        return one(SERVER_SELECT + " WHERE s.key = ?", SERVER_MAPPER, key);
    }

    public ServerRow findServerBySecretRef(String secretRef) {
        rls();
        return one(SERVER_SELECT + " WHERE s.secret_ref = ?", SERVER_MAPPER, secretRef);
    }

    public void insertServer(UUID id, UUID tenantId, String key, String name, String transport,
                             String endpoint, String authType, String secretRef, String authConfig,
                             String riskLevel, String status, String[] allowedHosts, String limits,
                             UUID createdBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.mcp_server
                    (id, tenant_id, key, name, transport, endpoint, auth_type, secret_ref,
                     auth_config, risk_level, status, allowed_hosts, limits, created_by, updated_by,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                """, id, tenantId, key, name, transport, endpoint, authType, secretRef, authConfig,
                riskLevel, status, allowedHosts, limits, createdBy, createdBy, now, now);
    }

    public void updateServer(UUID id, String name, String transport, String endpoint, String authType,
                             String secretRef, String authConfig, String riskLevel, String[] allowedHosts,
                             String limits, UUID updatedBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.mcp_server
                   SET name = COALESCE(?::text, name),
                       transport = COALESCE(?::text, transport),
                       endpoint = COALESCE(?::text, endpoint),
                       auth_type = COALESCE(?::text, auth_type),
                       secret_ref = COALESCE(?::text, secret_ref),
                       auth_config = CASE WHEN ?::jsonb IS NULL THEN auth_config ELSE ?::jsonb END,
                       risk_level = COALESCE(?::text, risk_level),
                       allowed_hosts = CASE WHEN ?::text[] IS NULL THEN allowed_hosts ELSE ?::text[] END,
                       limits = CASE WHEN ?::jsonb IS NULL THEN limits ELSE ?::jsonb END,
                       updated_by = ?,
                       updated_at = ?
                 WHERE id = ?
                """, name, transport, endpoint, authType, secretRef, authConfig, authConfig,
                riskLevel, allowedHosts, allowedHosts, limits, limits, updatedBy, now, id);
    }

    public void updateServerHealth(UUID id, String health, String lastError, OffsetDateTime testedAt) {
        rls();
        jdbc.update("""
                UPDATE cp.mcp_server
                   SET health = ?::jsonb, last_error = ?, last_tested_at = ?, updated_at = now()
                 WHERE id = ?
                """, health, lastError, testedAt, id);
    }

    public void updateServerStatus(UUID id, String status) {
        rls();
        jdbc.update("UPDATE cp.mcp_server SET status = ?, updated_at = now() WHERE id = ?", status, id);
    }

    public List<ToolRow> listTools(UUID serverId) {
        rls();
        return jdbc.query("""
                SELECT t.id, t.server_id, s.key AS server_key, t.tenant_id, t.name, t.description,
                       t.input_schema::text AS input_schema, t.output_schema::text AS output_schema,
                       t.risk_level, t.default_policy, t.schema_hash,
                       t.schema_warnings::text AS schema_warnings, t.enabled, t.created_at
                  FROM cp.mcp_tool t
                  JOIN cp.mcp_server s ON s.id = t.server_id
                 WHERE t.server_id = ?
                 ORDER BY t.name
                """, TOOL_MAPPER, serverId);
    }

    public List<ToolRow> listAllTools() {
        rls();
        return jdbc.query("""
                SELECT t.id, t.server_id, s.key AS server_key, t.tenant_id, t.name, t.description,
                       t.input_schema::text AS input_schema, t.output_schema::text AS output_schema,
                       t.risk_level, t.default_policy, t.schema_hash,
                       t.schema_warnings::text AS schema_warnings, t.enabled, t.created_at
                  FROM cp.mcp_tool t
                  JOIN cp.mcp_server s ON s.id = t.server_id
                 ORDER BY s.key, t.name
                """, TOOL_MAPPER);
    }

    public ToolRow findTool(UUID id) {
        rls();
        return one("""
                SELECT t.id, t.server_id, s.key AS server_key, t.tenant_id, t.name, t.description,
                       t.input_schema::text AS input_schema, t.output_schema::text AS output_schema,
                       t.risk_level, t.default_policy, t.schema_hash,
                       t.schema_warnings::text AS schema_warnings, t.enabled, t.created_at
                  FROM cp.mcp_tool t
                  JOIN cp.mcp_server s ON s.id = t.server_id
                 WHERE t.id = ?
                """, TOOL_MAPPER, id);
    }

    public ToolRow findToolByServerKeyAndName(String serverKey, String toolName) {
        rls();
        return one("""
                SELECT t.id, t.server_id, s.key AS server_key, t.tenant_id, t.name, t.description,
                       t.input_schema::text AS input_schema, t.output_schema::text AS output_schema,
                       t.risk_level, t.default_policy, t.schema_hash,
                       t.schema_warnings::text AS schema_warnings, t.enabled, t.created_at
                  FROM cp.mcp_tool t
                  JOIN cp.mcp_server s ON s.id = t.server_id
                 WHERE s.key = ? AND t.name = ?
                """, TOOL_MAPPER, serverKey, toolName);
    }

    public void upsertTool(UUID id, UUID serverId, UUID tenantId, String name, String description,
                           String inputSchema, String outputSchema, String riskLevel,
                           String defaultPolicy, String schemaHash, String schemaWarnings,
                           boolean enabled) {
        rls();
        jdbc.update("""
                INSERT INTO cp.mcp_tool
                    (id, server_id, tenant_id, name, description, input_schema, output_schema,
                     risk_level, default_policy, schema_hash, schema_warnings, enabled,
                     last_discovered_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?::jsonb, ?, now(), now())
                ON CONFLICT (server_id, name) DO UPDATE
                   SET description = EXCLUDED.description,
                       input_schema = EXCLUDED.input_schema,
                       output_schema = EXCLUDED.output_schema,
                       risk_level = EXCLUDED.risk_level,
                       default_policy = EXCLUDED.default_policy,
                       schema_hash = EXCLUDED.schema_hash,
                       schema_warnings = EXCLUDED.schema_warnings,
                       enabled = EXCLUDED.enabled,
                       last_discovered_at = now()
                """, id, serverId, tenantId, name, description, inputSchema, outputSchema,
                riskLevel, defaultPolicy, schemaHash, schemaWarnings, enabled);
    }

    public void updateTool(UUID id, String description, String riskLevel, String defaultPolicy,
                           Boolean enabled) {
        rls();
        jdbc.update("""
                UPDATE cp.mcp_tool
                   SET description = COALESCE(?::text, description),
                       risk_level = COALESCE(?::text, risk_level),
                       default_policy = COALESCE(?::text, default_policy),
                       enabled = COALESCE(?::boolean, enabled)
                 WHERE id = ?
                """, description, riskLevel, defaultPolicy, enabled, id);
    }

    public void disableMissingTools(UUID serverId, List<String> names) {
        rls();
        if (names.isEmpty()) {
            jdbc.update("UPDATE cp.mcp_tool SET enabled = false WHERE server_id = ?", serverId);
        } else {
            jdbc.update("UPDATE cp.mcp_tool SET enabled = false WHERE server_id = ? AND NOT (name = ANY (?))",
                    serverId, names.toArray(new String[0]));
        }
    }

    public List<PolicyRow> listPolicies() {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, subject_type, subject_id, tool_ref, decision,
                       constraints::text AS constraints, created_at, updated_at
                  FROM cp.tool_policy ORDER BY created_at DESC
                """, POLICY_MAPPER);
    }

    public List<PolicyRow> findPolicies(String toolRef) {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, subject_type, subject_id, tool_ref, decision,
                       constraints::text AS constraints, created_at, updated_at
                  FROM cp.tool_policy
                 WHERE tool_ref = ? OR tool_ref = '*'
                 ORDER BY created_at
                """, POLICY_MAPPER, toolRef);
    }

    public void upsertPolicy(UUID id, UUID tenantId, String subjectType, String subjectId,
                             String toolRef, String decision, String constraints) {
        rls();
        jdbc.update("""
                INSERT INTO cp.tool_policy
                    (id, tenant_id, subject_type, subject_id, tool_ref, decision, constraints,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, now(), now())
                ON CONFLICT (tenant_id, subject_type, subject_id, tool_ref) DO UPDATE
                   SET decision = EXCLUDED.decision,
                       constraints = EXCLUDED.constraints,
                       updated_at = now()
                """, id, tenantId, subjectType, subjectId, toolRef, decision, constraints);
    }

    public void deletePolicy(UUID id) {
        rls();
        jdbc.update("DELETE FROM cp.tool_policy WHERE id = ?", id);
    }

    public CredentialRow findCredential(UUID id) {
        rls();
        return one("""
                SELECT id, tenant_id, name, type, ciphertext, fingerprint, rotation_at
                  FROM cp.credential WHERE id = ?
                """, CREDENTIAL_MAPPER, id);
    }

    public void insertCredential(UUID id, UUID tenantId, String name, String type, byte[] ciphertext,
                                 String fingerprint) {
        rls();
        jdbc.update("""
                INSERT INTO cp.credential (id, tenant_id, name, type, ciphertext, kms_key_id,
                                           fingerprint, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'local-envelope', ?, now(), now())
                """, id, tenantId, name, type, ciphertext, fingerprint);
    }

    public void updateCredential(UUID id, byte[] ciphertext, String fingerprint) {
        rls();
        jdbc.update("""
                UPDATE cp.credential SET ciphertext = ?, fingerprint = ?, updated_at = now()
                 WHERE id = ?
                """, ciphertext, fingerprint, id);
    }

    public void insertLease(UUID id, UUID tenantId, UUID credentialId, String runId, String toolRef,
                            String purpose, OffsetDateTime expiresAt) {
        rls();
        jdbc.update("""
                INSERT INTO cp.credential_lease
                    (id, tenant_id, credential_id, run_id, tool_ref, purpose, expires_at, used_at)
                VALUES (?, ?, ?, ?::uuid, ?, ?, ?, now())
                """, id, tenantId, credentialId, runId, toolRef, purpose, expiresAt);
    }

    private void rls() {
        TenantRlsSupport.apply(jdbc);
    }

    private <T> T one(String sql, RowMapper<T> mapper, Object... args) {
        try {
            return jdbc.queryForObject(sql, mapper, args);
        } catch (EmptyResultDataAccessException ex) {
            return null;
        }
    }

    public record ServerRow(
            UUID id, UUID tenantId, String key, String name, String transport, String endpoint,
            String authType, String secretRef, String authConfig, String riskLevel, String status,
            String[] allowedHosts, String limits, String health, OffsetDateTime lastTestedAt,
            String lastError, OffsetDateTime createdAt, OffsetDateTime updatedAt, long toolCount) {
    }

    public record ToolRow(
            UUID id, UUID serverId, String serverKey, UUID tenantId, String name, String description,
            String inputSchema, String outputSchema, String riskLevel, String defaultPolicy,
            String schemaHash, String schemaWarnings, boolean enabled, OffsetDateTime createdAt) {

        public String fullName() {
            return "mcp." + serverKey + "." + name;
        }
    }

    public record PolicyRow(
            UUID id, UUID tenantId, String subjectType, String subjectId, String toolRef,
            String decision, String constraints, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    public record CredentialRow(
            UUID id, UUID tenantId, String name, String type, byte[] ciphertext, String fingerprint,
            OffsetDateTime rotationAt) {
    }
}
