package com.forge.api.workflow;

import com.forge.common.db.TenantRlsSupport;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 工作流控制面持久化：所有访问都经 TenantRlsSupport 设置租户，受 RLS 约束。 */
@Repository
public class WorkflowStore {

    private static final RowMapper<WorkflowRow> WORKFLOW_MAPPER = (rs, rowNum) -> new WorkflowRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("key"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("status"),
            rs.getObject("current_version_id", UUID.class),
            rs.getObject("published_version_id", UUID.class),
            rs.getObject("created_by", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<VersionRow> VERSION_MAPPER = (rs, rowNum) -> new VersionRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("workflow_id", UUID.class),
            rs.getInt("version"),
            rs.getString("status"),
            rs.getString("spec"),
            rs.getString("spec_digest"),
            rs.getString("changelog"),
            rs.getObject("created_by", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("published_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<TriggerRow> TRIGGER_MAPPER = (rs, rowNum) -> new TriggerRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("workflow_id", UUID.class),
            rs.getObject("version_id", UUID.class),
            rs.getString("trigger_key"),
            rs.getString("type"),
            rs.getString("config"),
            rs.getBytes("secret_ciphertext"),
            rs.getString("secret_masked"),
            rs.getString("secret_fingerprint"),
            rs.getBoolean("enabled"),
            rs.getObject("next_run_at", OffsetDateTime.class),
            rs.getObject("last_run_at", OffsetDateTime.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<MatchRow> MATCH_MAPPER = (rs, rowNum) -> new MatchRow(
            rs.getObject("trigger_id", UUID.class),
            rs.getObject("workflow_id", UUID.class),
            rs.getString("workflow_key"),
            rs.getString("workflow_name"),
            rs.getObject("version_id", UUID.class),
            rs.getInt("version"),
            rs.getString("spec_digest"),
            rs.getString("spec"),
            rs.getString("trigger_key"),
            rs.getString("trigger_type"),
            rs.getString("config"),
            rs.getObject("next_run_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public WorkflowStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------- workflow ----------

    public List<WorkflowRow> listWorkflows() {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, key, name, description, status, current_version_id,
                       published_version_id, created_by, created_at, updated_at
                  FROM cp.workflow ORDER BY created_at DESC, key
                """, WORKFLOW_MAPPER);
    }

    public WorkflowRow findWorkflow(UUID id) {
        rls();
        return one("""
                SELECT id, tenant_id, key, name, description, status, current_version_id,
                       published_version_id, created_by, created_at, updated_at
                  FROM cp.workflow WHERE id = ?
                """, WORKFLOW_MAPPER, id);
    }

    public WorkflowRow findWorkflowByKey(String key) {
        rls();
        return one("""
                SELECT id, tenant_id, key, name, description, status, current_version_id,
                       published_version_id, created_by, created_at, updated_at
                  FROM cp.workflow WHERE key = ?
                """, WORKFLOW_MAPPER, key);
    }

    public void insertWorkflow(UUID id, UUID tenantId, String key, String name, String description,
                               UUID createdBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.workflow
                    (id, tenant_id, key, name, description, status, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'active', ?, ?, ?)
                """, id, tenantId, key, name, description, createdBy, now, now);
    }

    public void updateWorkflow(UUID id, String name, String description, String status,
                               OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow
                   SET name = COALESCE(?::text, name),
                       description = COALESCE(?::text, description),
                       status = COALESCE(?::text, status),
                       updated_at = ?
                 WHERE id = ?
                """, name, description, status, now, id);
    }

    public void setCurrentVersion(UUID id, UUID versionId, OffsetDateTime now) {
        rls();
        jdbc.update("UPDATE cp.workflow SET current_version_id = ?, updated_at = ? WHERE id = ?",
                versionId, now, id);
    }

    public void setPublishedVersion(UUID id, UUID versionId, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow
                   SET published_version_id = ?, current_version_id = ?, updated_at = ?
                 WHERE id = ?
                """, versionId, versionId, now, id);
    }

    // ---------- version ----------

    public List<VersionRow> listVersions(UUID workflowId) {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, workflow_id, version, status, spec::text AS spec, spec_digest,
                       changelog, created_by, created_at, published_at, updated_at
                  FROM cp.workflow_version WHERE workflow_id = ? ORDER BY version DESC
                """, VERSION_MAPPER, workflowId);
    }

    public VersionRow findVersion(UUID workflowId, int version) {
        rls();
        return one("""
                SELECT id, tenant_id, workflow_id, version, status, spec::text AS spec, spec_digest,
                       changelog, created_by, created_at, published_at, updated_at
                  FROM cp.workflow_version WHERE workflow_id = ? AND version = ?
                """, VERSION_MAPPER, workflowId, version);
    }

    public VersionRow findVersionById(UUID versionId) {
        rls();
        return one("""
                SELECT id, tenant_id, workflow_id, version, status, spec::text AS spec, spec_digest,
                       changelog, created_by, created_at, published_at, updated_at
                  FROM cp.workflow_version WHERE id = ?
                """, VERSION_MAPPER, versionId);
    }

    public VersionRow latestVersion(UUID workflowId) {
        rls();
        return one("""
                SELECT id, tenant_id, workflow_id, version, status, spec::text AS spec, spec_digest,
                       changelog, created_by, created_at, published_at, updated_at
                  FROM cp.workflow_version WHERE workflow_id = ? ORDER BY version DESC LIMIT 1
                """, VERSION_MAPPER, workflowId);
    }

    public VersionRow publishedVersion(UUID workflowId) {
        rls();
        return one("""
                SELECT id, tenant_id, workflow_id, version, status, spec::text AS spec, spec_digest,
                       changelog, created_by, created_at, published_at, updated_at
                  FROM cp.workflow_version WHERE workflow_id = ? AND status = 'published'
                  ORDER BY version DESC LIMIT 1
                """, VERSION_MAPPER, workflowId);
    }

    public int maxVersion(UUID workflowId) {
        rls();
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(max(version), 0) FROM cp.workflow_version WHERE workflow_id = ?",
                Integer.class, workflowId);
        return max == null ? 0 : max;
    }

    public void insertVersion(UUID id, UUID tenantId, UUID workflowId, int version, String specJson,
                              String digest, String changelog, UUID createdBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.workflow_version
                    (id, tenant_id, workflow_id, version, status, spec, spec_digest, changelog,
                     created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'draft', ?::jsonb, ?, ?, ?, ?, ?)
                """, id, tenantId, workflowId, version, specJson, digest, changelog, createdBy, now, now);
    }

    public void updateVersionSpec(UUID versionId, String specJson, String digest, String changelog,
                                  OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow_version
                   SET spec = ?::jsonb, spec_digest = ?, changelog = COALESCE(?::text, changelog),
                       updated_at = ?
                 WHERE id = ? AND status = 'draft'
                """, specJson, digest, changelog, now, versionId);
    }

    public void publishVersion(UUID versionId, String specJson, String digest, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow_version
                   SET spec = ?::jsonb, spec_digest = ?, status = 'published',
                       published_at = ?, updated_at = ?
                 WHERE id = ? AND status = 'draft'
                """, specJson, digest, now, now, versionId);
    }

    public void deprecateOtherPublished(UUID workflowId, UUID keepVersionId, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow_version
                   SET status = 'deprecated', updated_at = ?
                 WHERE workflow_id = ? AND status = 'published' AND id <> ?
                """, now, workflowId, keepVersionId);
    }

    // ---------- trigger ----------

    public List<TriggerRow> listTriggers(UUID versionId) {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, workflow_id, version_id, trigger_key, type, config::text AS config,
                       secret_ciphertext, secret_masked, secret_fingerprint, enabled, next_run_at,
                       last_run_at, created_at, updated_at
                  FROM cp.workflow_trigger WHERE version_id = ? ORDER BY trigger_key
                """, TRIGGER_MAPPER, versionId);
    }

    public void deleteTriggers(UUID versionId) {
        rls();
        jdbc.update("DELETE FROM cp.workflow_trigger WHERE version_id = ?", versionId);
    }

    public void insertTrigger(UUID id, UUID tenantId, UUID workflowId, UUID versionId, String triggerKey,
                              String type, String configJson, byte[] secretCiphertext, String secretMasked,
                              String secretFingerprint, OffsetDateTime nextRunAt, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.workflow_trigger
                    (id, tenant_id, workflow_id, version_id, trigger_key, type, config, secret_ciphertext,
                     secret_masked, secret_fingerprint, enabled, next_run_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, true, ?, ?, ?)
                """, id, tenantId, workflowId, versionId, triggerKey, type, configJson,
                secretCiphertext, secretMasked, secretFingerprint, nextRunAt, now, now);
    }

    public void updateTriggerNextRun(UUID triggerId, OffsetDateTime nextRunAt, OffsetDateTime lastRunAt) {
        rls();
        jdbc.update("""
                UPDATE cp.workflow_trigger
                   SET next_run_at = ?, last_run_at = COALESCE(?::timestamptz, last_run_at), updated_at = now()
                 WHERE id = ?
                """, nextRunAt, lastRunAt, triggerId);
    }

    @Transactional(readOnly = true)
    public WebhookTriggerRow findWebhookTrigger(String workflowKey, String triggerKey) {
        rls();
        return one("""
                SELECT t.id AS trigger_id, t.workflow_id, w.key AS workflow_key, w.name AS workflow_name,
                       t.version_id, v.version, v.spec_digest, v.spec::text AS spec,
                       t.trigger_key, t.type AS trigger_type, t.config::text AS config,
                       t.secret_ciphertext, t.next_run_at
                  FROM cp.workflow_trigger t
                  JOIN cp.workflow w ON w.id = t.workflow_id
                  JOIN cp.workflow_version v ON v.id = t.version_id
                 WHERE w.key = ? AND w.status = 'active'
                   AND v.status = 'published'
                   AND t.trigger_key = ? AND t.type = 'webhook' AND t.enabled
                """, (rs, rowNum) -> new WebhookTriggerRow(
                rs.getObject("trigger_id", UUID.class),
                rs.getObject("workflow_id", UUID.class),
                rs.getString("workflow_key"),
                rs.getString("workflow_name"),
                rs.getObject("version_id", UUID.class),
                rs.getInt("version"),
                rs.getString("spec_digest"),
                rs.getString("spec"),
                rs.getString("trigger_key"),
                rs.getString("config"),
                rs.getBytes("secret_ciphertext")), workflowKey, triggerKey);
    }

    public List<MatchRow> listPublishedTriggersByType(String triggerType) {
        rls();
        return jdbc.query("""
                SELECT t.id AS trigger_id, t.workflow_id, w.key AS workflow_key, w.name AS workflow_name,
                       t.version_id, v.version, v.spec_digest, v.spec::text AS spec,
                       t.trigger_key, t.type AS trigger_type, t.config::text AS config, t.next_run_at
                  FROM cp.workflow_trigger t
                  JOIN cp.workflow w ON w.id = t.workflow_id
                  JOIN cp.workflow_version v ON v.id = t.version_id
                 WHERE t.type = ? AND t.enabled AND v.status = 'published' AND w.status = 'active'
                 ORDER BY w.key, t.trigger_key
                """, MATCH_MAPPER, triggerType);
    }

    public List<MatchRow> claimDueSchedules(OffsetDateTime now, int limit) {
        rls();
        return jdbc.query("""
                SELECT t.id AS trigger_id, t.workflow_id, w.key AS workflow_key, w.name AS workflow_name,
                       t.version_id, v.version, v.spec_digest, v.spec::text AS spec,
                       t.trigger_key, t.type AS trigger_type, t.config::text AS config, t.next_run_at
                  FROM cp.workflow_trigger t
                  JOIN cp.workflow w ON w.id = t.workflow_id
                  JOIN cp.workflow_version v ON v.id = t.version_id
                 WHERE t.type = 'schedule' AND t.enabled AND v.status = 'published' AND w.status = 'active'
                   AND t.next_run_at IS NOT NULL AND t.next_run_at <= ?
                 ORDER BY t.next_run_at
                 LIMIT ?
                 FOR UPDATE OF t SKIP LOCKED
                """, MATCH_MAPPER, now, limit);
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

    public record WorkflowRow(
            UUID id, UUID tenantId, String key, String name, String description, String status,
            UUID currentVersionId, UUID publishedVersionId, UUID createdBy,
            OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    public record VersionRow(
            UUID id, UUID tenantId, UUID workflowId, int version, String status, String spec,
            String specDigest, String changelog, UUID createdBy, OffsetDateTime createdAt,
            OffsetDateTime publishedAt, OffsetDateTime updatedAt) {
    }

    public record TriggerRow(
            UUID id, UUID tenantId, UUID workflowId, UUID versionId, String triggerKey, String type,
            String config, byte[] secretCiphertext, String secretMasked, String secretFingerprint,
            boolean enabled, OffsetDateTime nextRunAt, OffsetDateTime lastRunAt,
            OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    public record WebhookTriggerRow(
            UUID triggerId, UUID workflowId, String workflowKey, String workflowName, UUID versionId,
            int version, String specDigest, String spec, String triggerKey, String config,
            byte[] secretCiphertext) {
    }

    public record MatchRow(
            UUID triggerId, UUID workflowId, String workflowKey, String workflowName, UUID versionId,
            int version, String specDigest, String spec, String triggerKey, String triggerType,
            String config, OffsetDateTime nextRunAt) {
    }
}
