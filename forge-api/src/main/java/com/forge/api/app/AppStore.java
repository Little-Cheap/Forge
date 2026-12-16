package com.forge.api.app;

import com.forge.common.db.TenantRlsSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 应用平台持久化。统一使用 JdbcTemplate + 显式 RLS 会话变量：
 * 每个方法都要求处于事务中，并先执行 {@link TenantRlsSupport#apply(JdbcTemplate)}。
 */
@Repository
public class AppStore {

    private static final String APP_SELECT = """
            SELECT a.id, a.tenant_id, a.key, a.name, a.description, a.template_key, a.owner_id,
                   a.status, a.created_at, a.updated_at,
                   v.version AS latest_version, v.status AS latest_version_status,
                   (SELECT count(*) FROM cp.app_deployment d WHERE d.app_id = a.id) AS deployment_count
              FROM cp.app a
              LEFT JOIN LATERAL (
                    SELECT version, status FROM cp.app_version
                     WHERE app_id = a.id ORDER BY version DESC LIMIT 1
              ) v ON true
            """;

    private static final RowMapper<AppRows.AppRow> APP_MAPPER = (rs, rowNum) -> new AppRows.AppRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("key"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("template_key"),
            rs.getObject("owner_id", UUID.class),
            rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class),
            rs.getObject("latest_version", Integer.class),
            rs.getString("latest_version_status"),
            rs.getInt("deployment_count"));

    private static final RowMapper<AppRows.VersionRow> VERSION_MAPPER = (rs, rowNum) -> new AppRows.VersionRow(
            rs.getObject("id", UUID.class),
            rs.getObject("app_id", UUID.class),
            rs.getInt("version"),
            rs.getString("spec"),
            rs.getString("schema_version"),
            rs.getString("bundle_digest"),
            rs.getString("status"),
            rs.getString("changelog"),
            rs.getObject("created_by", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("published_at", OffsetDateTime.class));

    private static final RowMapper<AppRows.DeploymentRow> DEPLOYMENT_MAPPER = (rs, rowNum) ->
            new AppRows.DeploymentRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("app_id", UUID.class),
                    rs.getObject("app_version_id", UUID.class),
                    rs.getInt("version"),
                    rs.getString("environment"),
                    rs.getString("driver"),
                    rs.getString("unit_ref"),
                    rs.getString("access_url"),
                    rs.getString("status"),
                    rs.getString("health"),
                    rs.getString("runtime"),
                    rs.getString("failure_reason"),
                    rs.getObject("previous_id", UUID.class),
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<AppRows.TriggerRow> TRIGGER_MAPPER = (rs, rowNum) -> new AppRows.TriggerRow(
            rs.getObject("id", UUID.class),
            rs.getObject("app_id", UUID.class),
            rs.getObject("app_version_id", UUID.class),
            rs.getString("type"),
            rs.getString("key"),
            rs.getString("config"),
            rs.getBoolean("enabled"));

    private static final RowMapper<AppRows.RouteRow> ROUTE_MAPPER = (rs, rowNum) -> new AppRows.RouteRow(
            rs.getObject("id", UUID.class),
            rs.getObject("app_id", UUID.class),
            rs.getObject("deployment_id", UUID.class),
            rs.getString("environment"),
            rs.getString("path"),
            rs.getString("access_url"),
            rs.getString("status"),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<AppRows.PolicyRow> POLICY_MAPPER = (rs, rowNum) -> new AppRows.PolicyRow(
            rs.getObject("id", UUID.class),
            rs.getObject("app_id", UUID.class),
            rs.getString("visibility"),
            toStringArray(rs.getArray("roles")),
            rs.getBoolean("allow_anonymous"),
            rs.getObject("updated_by", UUID.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<AppRows.AgentRefRow> AGENT_REF_MAPPER = (rs, rowNum) ->
            new AppRows.AgentRefRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("status"),
                    rs.getObject("published_version", Integer.class));

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AppStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---------------------------------------------------------------- 应用

    List<AppRows.AppRow> listApps() {
        rls();
        return jdbc.query(APP_SELECT + " ORDER BY a.updated_at DESC, a.key", APP_MAPPER);
    }

    AppRows.AppRow findApp(UUID appId) {
        rls();
        return one(APP_SELECT + " WHERE a.id = ?", APP_MAPPER, appId);
    }

    AppRows.AppRow findAppByKey(String key) {
        rls();
        return one(APP_SELECT + " WHERE a.key = ?", APP_MAPPER, key);
    }

    void insertApp(UUID id, UUID tenantId, String key, String name, String description,
                   String templateKey, UUID ownerId, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.app (id, tenant_id, key, name, description, template_key, owner_id,
                                    status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?::text, ?::text, ?, 'active', ?, ?)
                """, id, tenantId, key, name, description, templateKey, ownerId, now, now);
    }

    void updateApp(UUID appId, String name, String description, String status, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.app SET name = coalesce(?::text, name), description = coalesce(?::text, description),
                                  status = coalesce(?::text, status), updated_at = ?
                 WHERE id = ?
                """, name, description, status, now, appId);
    }

    // ---------------------------------------------------------------- 版本

    List<AppRows.VersionRow> listVersions(UUID appId) {
        rls();
        return jdbc.query("""
                SELECT id, app_id, version, spec::text AS spec, schema_version, bundle_digest,
                       status, changelog, created_by, created_at, published_at
                  FROM cp.app_version WHERE app_id = ? ORDER BY version DESC
                """, VERSION_MAPPER, appId);
    }

    AppRows.VersionRow findVersion(UUID appId, int version) {
        rls();
        return one("""
                SELECT id, app_id, version, spec::text AS spec, schema_version, bundle_digest,
                       status, changelog, created_by, created_at, published_at
                  FROM cp.app_version WHERE app_id = ? AND version = ?
                """, VERSION_MAPPER, appId, version);
    }

    AppRows.VersionRow findVersionById(UUID versionId) {
        rls();
        return one("""
                SELECT id, app_id, version, spec::text AS spec, schema_version, bundle_digest,
                       status, changelog, created_by, created_at, published_at
                  FROM cp.app_version WHERE id = ?
                """, VERSION_MAPPER, versionId);
    }

    AppRows.VersionRow latestVersion(UUID appId) {
        rls();
        return one("""
                SELECT id, app_id, version, spec::text AS spec, schema_version, bundle_digest,
                       status, changelog, created_by, created_at, published_at
                  FROM cp.app_version WHERE app_id = ? ORDER BY version DESC LIMIT 1
                """, VERSION_MAPPER, appId);
    }

    AppRows.VersionRow latestPublished(UUID appId) {
        rls();
        return one("""
                SELECT id, app_id, version, spec::text AS spec, schema_version, bundle_digest,
                       status, changelog, created_by, created_at, published_at
                  FROM cp.app_version
                 WHERE app_id = ? AND status IN ('published','deprecated')
                 ORDER BY version DESC LIMIT 1
                """, VERSION_MAPPER, appId);
    }

    void insertVersion(UUID id, UUID appId, UUID tenantId, int version, String spec,
                       String changelog, UUID createdBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.app_version (id, app_id, tenant_id, version, spec, schema_version,
                                            status, changelog, created_by, created_at)
                VALUES (?, ?, ?, ?, ?::jsonb, 'forge/v1', 'draft', ?::text, ?, ?)
                """, id, appId, tenantId, version, spec, changelog, createdBy, now);
    }

    int updateDraftSpec(UUID appId, int version, String spec, String changelog) {
        rls();
        return jdbc.update("""
                UPDATE cp.app_version
                   SET spec = ?::jsonb, changelog = coalesce(?, changelog), bundle_digest = NULL
                 WHERE app_id = ? AND version = ? AND status = 'draft'
                """, spec, changelog, appId, version);
    }

    int publishVersion(UUID versionId, String digest) {
        rls();
        return jdbc.update("""
                UPDATE cp.app_version
                   SET status = 'published', published_at = now(), bundle_digest = ?
                 WHERE id = ? AND status = 'draft'
                """, digest, versionId);
    }

    void deprecateOtherPublished(UUID appId, UUID keepVersionId) {
        rls();
        jdbc.update("""
                UPDATE cp.app_version SET status = 'deprecated'
                 WHERE app_id = ? AND status = 'published' AND id <> ?
                """, appId, keepVersionId);
    }

    // ---------------------------------------------------------------- 触发器

    List<AppRows.TriggerRow> listTriggers(UUID appVersionId) {
        rls();
        return jdbc.query("""
                SELECT id, app_id, app_version_id, type, key, config::text AS config, enabled
                  FROM cp.app_trigger WHERE app_version_id = ? ORDER BY type, key
                """, TRIGGER_MAPPER, appVersionId);
    }

    List<AppRows.TriggerRow> listLatestTriggers(UUID appId) {
        rls();
        return jdbc.query("""
                SELECT t.id, t.app_id, t.app_version_id, t.type, t.key, t.config::text AS config, t.enabled
                  FROM cp.app_trigger t
                  JOIN (SELECT id FROM cp.app_version WHERE app_id = ? ORDER BY version DESC LIMIT 1) v
                    ON v.id = t.app_version_id
                 ORDER BY t.type, t.key
                """, TRIGGER_MAPPER, appId);
    }

    void deleteTriggers(UUID appVersionId) {
        rls();
        jdbc.update("DELETE FROM cp.app_trigger WHERE app_version_id = ?", appVersionId);
    }

    void insertTrigger(UUID id, UUID appId, UUID appVersionId, UUID tenantId, String type,
                       String key, String configJson, boolean enabled) {
        rls();
        jdbc.update("""
                INSERT INTO cp.app_trigger (id, app_id, app_version_id, tenant_id, type, key, config, enabled)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                """, id, appId, appVersionId, tenantId, type, key, configJson, enabled);
    }

    // ---------------------------------------------------------------- 部署

    AppRows.DeploymentRow findDeployment(UUID deploymentId) {
        rls();
        return one(deploymentSelect() + " WHERE d.id = ?", DEPLOYMENT_MAPPER, deploymentId);
    }

    List<AppRows.DeploymentRow> listDeployments(UUID appId) {
        rls();
        return jdbc.query(deploymentSelect() + " WHERE d.app_id = ? ORDER BY d.created_at DESC",
                DEPLOYMENT_MAPPER, appId);
    }

    AppRows.DeploymentRow findActiveDeployment(UUID appId, String environment) {
        rls();
        return one(deploymentSelect()
                + " WHERE d.app_id = ? AND d.environment = ? AND d.status = 'active'"
                + " ORDER BY d.created_at DESC LIMIT 1", DEPLOYMENT_MAPPER, appId, environment);
    }

    void insertDeployment(UUID id, UUID appId, UUID appVersionId, UUID tenantId, String environment,
                          String driver, String status, UUID previousId, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.app_deployment (id, app_id, app_version_id, tenant_id, environment, driver,
                                               status, previous_id, health, runtime, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::uuid, '{}'::jsonb, '{}'::jsonb, ?, ?)
                """, id, appId, appVersionId, tenantId, environment, driver, status, previousId, now, now);
    }

    void finishDeployment(UUID deploymentId, String status, String unitRef, String accessUrl,
                          String healthJson, String runtimeJson, String failureReason, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.app_deployment
                   SET status = ?, unit_ref = ?::text, access_url = ?::text, health = ?::jsonb,
                       runtime = ?::jsonb, failure_reason = ?::text, updated_at = ?
                 WHERE id = ?
                """, status, unitRef, accessUrl, healthJson, runtimeJson, failureReason, now, deploymentId);
    }

    void updateDeploymentHealth(UUID deploymentId, String status, String healthJson,
                                String runtimeJson, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.app_deployment
                   SET status = ?, health = ?::jsonb, runtime = ?::jsonb, updated_at = ?
                 WHERE id = ?
                """, status, healthJson, runtimeJson, now, deploymentId);
    }

    void markDeploymentStatus(UUID deploymentId, String status, OffsetDateTime now) {
        rls();
        jdbc.update("UPDATE cp.app_deployment SET status = ?, updated_at = ? WHERE id = ?",
                status, now, deploymentId);
    }

    void markOtherActiveSuperseded(UUID appId, String environment, UUID keepDeploymentId, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.app_deployment SET status = 'superseded', updated_at = ?
                 WHERE app_id = ? AND environment = ? AND status = 'active' AND id <> ?
                """, now, appId, environment, keepDeploymentId);
    }

    // ---------------------------------------------------------------- 路由

    List<AppRows.RouteRow> listRoutes(UUID appId) {
        rls();
        return jdbc.query("""
                SELECT id, app_id, deployment_id, environment, path, access_url, status, updated_at
                  FROM cp.app_route WHERE app_id = ? ORDER BY environment
                """, ROUTE_MAPPER, appId);
    }

    AppRows.RouteRow findRoute(UUID appId, String environment) {
        rls();
        return one("""
                SELECT id, app_id, deployment_id, environment, path, access_url, status, updated_at
                  FROM cp.app_route WHERE app_id = ? AND environment = ?
                """, ROUTE_MAPPER, appId, environment);
    }

    void upsertRoute(UUID id, UUID tenantId, UUID appId, UUID deploymentId, String environment,
                     String path, String accessUrl, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.app_route (id, tenant_id, app_id, deployment_id, environment, path,
                                          access_url, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'active', ?, ?)
                ON CONFLICT (app_id, environment) DO UPDATE
                   SET deployment_id = EXCLUDED.deployment_id, path = EXCLUDED.path,
                       access_url = EXCLUDED.access_url, status = 'active', updated_at = EXCLUDED.updated_at
                """, id, tenantId, appId, deploymentId, environment, path, accessUrl, now, now);
    }

    void deactivateRoutes(UUID appId, OffsetDateTime now) {
        rls();
        jdbc.update("UPDATE cp.app_route SET status = 'inactive', updated_at = ? WHERE app_id = ?",
                now, appId);
    }

    // ---------------------------------------------------------------- 访问策略

    AppRows.PolicyRow findPolicy(UUID appId) {
        rls();
        return one("""
                SELECT id, app_id, visibility, roles, allow_anonymous, updated_by, updated_at
                  FROM cp.app_access_policy WHERE app_id = ?
                """, POLICY_MAPPER, appId);
    }

    void upsertPolicy(UUID id, UUID tenantId, UUID appId, String visibility, String[] roles,
                      boolean allowAnonymous, UUID updatedBy, OffsetDateTime now) {
        rls();
        jdbc.update(connection -> {
            java.sql.PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO cp.app_access_policy (id, tenant_id, app_id, visibility, roles,
                                                     allow_anonymous, updated_by, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (app_id) DO UPDATE
                       SET visibility = EXCLUDED.visibility, roles = EXCLUDED.roles,
                           allow_anonymous = EXCLUDED.allow_anonymous, updated_by = EXCLUDED.updated_by,
                           updated_at = EXCLUDED.updated_at
                    """);
            statement.setObject(1, id);
            statement.setObject(2, tenantId);
            statement.setObject(3, appId);
            statement.setString(4, visibility);
            statement.setArray(5, connection.createArrayOf("text", roles));
            statement.setBoolean(6, allowAnonymous);
            statement.setObject(7, updatedBy);
            statement.setObject(8, now);
            statement.setObject(9, now);
            return statement;
        });
    }

    // ---------------------------------------------------------------- 工具

    AppRows.AgentRefRow findAgentByKey(String agentKey) {
        rls();
        return one("""
                SELECT a.id, a.status,
                       (SELECT max(v.version) FROM cp.agent_version v
                         WHERE v.agent_id = a.id AND v.status = 'published') AS published_version
                  FROM cp.agent a WHERE a.key = ?
                """, AGENT_REF_MAPPER, agentKey);
    }

    String findTenantCode(UUID tenantId) {
        rls();
        try {
            return jdbc.queryForObject("SELECT code FROM cp.tenant WHERE id = ?", String.class, tenantId);
        } catch (EmptyResultDataAccessException ex) {
            return null;
        }
    }

    Map<String, Object> parseObject(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception ex) {
            throw new IllegalStateException("应用 JSON 字段损坏", ex);
        }
    }

    String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("应用 JSON 序列化失败", ex);
        }
    }

    private String deploymentSelect() {
        return """
                SELECT d.id, d.app_id, d.app_version_id, v.version, d.environment, d.driver,
                       d.unit_ref, d.access_url, d.status, d.health::text AS health,
                       d.runtime::text AS runtime, d.failure_reason, d.previous_id,
                       d.created_at, d.updated_at
                  FROM cp.app_deployment d
                  JOIN cp.app_version v ON v.id = d.app_version_id
                """;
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

    private static String[] toStringArray(java.sql.Array array) {
        if (array == null) {
            return new String[0];
        }
        try {
            return (String[]) array.getArray();
        } catch (Exception ex) {
            throw new IllegalStateException("无法读取 text[]", ex);
        }
    }
}
