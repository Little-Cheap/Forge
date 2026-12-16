package com.forge.api.agent;

import com.forge.api.team.TeamRows;
import com.forge.common.db.TenantRlsSupport;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Agent / Team 控制面持久化。所有方法都要求在事务内调用，并先设置 RLS 会话变量；
 * cp schema 归 forge-api 所有，运行时只能通过内部接口读取已发布定义。
 */
@Repository
public class AgentTeamStore {

    private static final String AGENT_SELECT = """
            SELECT a.id, a.tenant_id, a.key, a.name, a.description, a.owner_id, a.current_version_id,
                   a.visibility, a.status, a.template_key, a.created_at, a.updated_at,
                   v.version AS current_version, v.status AS current_version_status,
                   v.spec::text AS current_spec,
                   (SELECT max(pv.version) FROM cp.agent_version pv
                     WHERE pv.agent_id = a.id AND pv.status = 'published') AS published_version
              FROM cp.agent a
              LEFT JOIN cp.agent_version v ON v.id = a.current_version_id
            """;

    private static final RowMapper<AgentRows.AgentRow> AGENT_MAPPER = (rs, rowNum) -> new AgentRows.AgentRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("key"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getObject("owner_id", UUID.class),
            rs.getObject("current_version_id", UUID.class),
            rs.getString("visibility"),
            rs.getString("status"),
            rs.getString("template_key"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class),
            rs.getObject("current_version", Integer.class),
            rs.getString("current_version_status"),
            rs.getString("current_spec"),
            rs.getObject("published_version", Integer.class));

    private static final RowMapper<AgentRows.VersionRow> VERSION_MAPPER = (rs, rowNum) ->
            new AgentRows.VersionRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("agent_id", UUID.class),
                    rs.getInt("version"),
                    rs.getString("spec"),
                    rs.getString("status"),
                    rs.getString("changelog"),
                    rs.getObject("created_by", UUID.class),
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("published_at", OffsetDateTime.class));

    private static final RowMapper<AgentRows.AgentRefRow> AGENT_REF_MAPPER = (rs, rowNum) ->
            new AgentRows.AgentRefRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("key"),
                    rs.getString("name"),
                    rs.getString("status"),
                    rs.getObject("published_version_id", UUID.class),
                    rs.getObject("published_version", Integer.class),
                    rs.getString("published_spec"));

    private static final RowMapper<TeamRows.TeamRow> TEAM_MAPPER = (rs, rowNum) -> new TeamRows.TeamRow(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getString("key"),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("topology"),
            rs.getString("spec"),
            rs.getInt("version"),
            rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class));

    private static final RowMapper<TeamRows.MemberRow> MEMBER_MAPPER = (rs, rowNum) -> new TeamRows.MemberRow(
            rs.getObject("team_id", UUID.class),
            rs.getObject("agent_id", UUID.class),
            rs.getString("role"),
            rs.getString("delegation"),
            rs.getInt("max_concurrency"),
            rs.getInt("member_order"),
            rs.getString("agent_key"),
            rs.getString("agent_name"),
            rs.getString("agent_status"),
            rs.getObject("published_version_id", UUID.class),
            rs.getObject("published_version", Integer.class),
            rs.getString("published_spec"));

    private final JdbcTemplate jdbc;

    public AgentTeamStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- Agent

    public List<AgentRows.AgentRow> listAgents() {
        rls();
        return jdbc.query(AGENT_SELECT + " WHERE a.deleted_at IS NULL"
                + " ORDER BY a.updated_at DESC, a.key", AGENT_MAPPER);
    }

    public AgentRows.AgentRow findAgent(UUID agentId) {
        rls();
        return one(AGENT_SELECT + " WHERE a.id = ? AND a.deleted_at IS NULL", AGENT_MAPPER, agentId);
    }

    public AgentRows.AgentRow findAgentByKey(String key) {
        rls();
        return one(AGENT_SELECT + " WHERE a.key = ? AND a.deleted_at IS NULL", AGENT_MAPPER, key);
    }

    public List<AgentRows.VersionRow> listVersions(UUID agentId) {
        rls();
        return jdbc.query("""
                SELECT id, agent_id, version, spec::text AS spec, status, changelog, created_by,
                       created_at, published_at
                  FROM cp.agent_version WHERE agent_id = ? ORDER BY version DESC
                """, VERSION_MAPPER, agentId);
    }

    public AgentRows.AgentRefRow findAgentRef(UUID agentId) {
        rls();
        return one("""
                SELECT a.id, a.key, a.name, a.status,
                       pv.id AS published_version_id, pv.version AS published_version,
                       pv.spec::text AS published_spec
                  FROM cp.agent a
                  LEFT JOIN LATERAL (
                        SELECT id, version, spec FROM cp.agent_version
                         WHERE agent_id = a.id AND status = 'published'
                         ORDER BY version DESC LIMIT 1
                  ) pv ON true
                 WHERE a.id = ? AND a.deleted_at IS NULL
                """, AGENT_REF_MAPPER, agentId);
    }

    public void insertAgent(UUID id, UUID tenantId, String key, String name, String description,
                            UUID ownerId, String visibility, String templateKey, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.agent (id, tenant_id, key, name, description, owner_id,
                                      visibility, status, template_key, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'active', ?::text, ?, ?)
                """, id, tenantId, key, name, description, ownerId, visibility, templateKey, now, now);
    }

    public void insertVersion(UUID id, UUID agentId, UUID tenantId, int version, String spec,
                              String changelog, UUID createdBy, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.agent_version (id, agent_id, tenant_id, version, spec, schema_version,
                                              status, changelog, created_by, created_at, published_at)
                VALUES (?, ?, ?, ?, ?::jsonb, 'forge/v1', 'published', ?::text, ?, ?, ?)
                """, id, agentId, tenantId, version, spec, changelog, createdBy, now, now);
    }

    public void setCurrentVersion(UUID agentId, UUID versionId, OffsetDateTime now) {
        rls();
        jdbc.update("UPDATE cp.agent SET current_version_id = ?, updated_at = ? WHERE id = ?",
                versionId, now, agentId);
    }

    public void updateAgent(UUID agentId, String name, String description, String status,
                            String visibility, OffsetDateTime now) {
        rls();
        jdbc.update("""
                UPDATE cp.agent
                   SET name = COALESCE(?::text, name),
                       description = COALESCE(?::text, description),
                       status = COALESCE(?::text, status),
                       visibility = COALESCE(?::text, visibility),
                       updated_at = ?
                 WHERE id = ?
                """, name, description, status, visibility, now, agentId);
    }

    // ---------------------------------------------------------------- Team

    public List<TeamRows.TeamRow> listTeams() {
        rls();
        return jdbc.query("""
                SELECT id, tenant_id, key, name, description, topology, spec::text AS spec, version,
                       status, created_at, updated_at
                  FROM cp.team ORDER BY updated_at DESC, key
                """, TEAM_MAPPER);
    }

    public TeamRows.TeamRow findTeam(UUID teamId) {
        rls();
        return one("""
                SELECT id, tenant_id, key, name, description, topology, spec::text AS spec, version,
                       status, created_at, updated_at
                  FROM cp.team WHERE id = ?
                """, TEAM_MAPPER, teamId);
    }

    public TeamRows.TeamRow findTeamByKey(String key) {
        rls();
        return one("""
                SELECT id, tenant_id, key, name, description, topology, spec::text AS spec, version,
                       status, created_at, updated_at
                  FROM cp.team WHERE key = ?
                """, TEAM_MAPPER, key);
    }

    public List<TeamRows.MemberRow> listMembers(UUID teamId) {
        rls();
        return jdbc.query("""
                SELECT tm.team_id, tm.agent_id, tm.role, tm.delegation::text AS delegation,
                       tm.max_concurrency, tm.member_order,
                       a.key AS agent_key, a.name AS agent_name, a.status AS agent_status,
                       pv.id AS published_version_id, pv.version AS published_version,
                       pv.spec::text AS published_spec
                  FROM cp.team_member tm
                  JOIN cp.agent a ON a.id = tm.agent_id
                  LEFT JOIN LATERAL (
                        SELECT id, version, spec FROM cp.agent_version
                         WHERE agent_id = a.id AND status = 'published'
                         ORDER BY version DESC LIMIT 1
                  ) pv ON true
                 WHERE tm.team_id = ?
                 ORDER BY tm.member_order, tm.agent_id
                """, MEMBER_MAPPER, teamId);
    }

    public void insertTeam(UUID id, UUID tenantId, String key, String name, String description,
                           String topology, String spec, OffsetDateTime now) {
        rls();
        jdbc.update("""
                INSERT INTO cp.team (id, tenant_id, key, name, description, topology, spec, version,
                                     status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, 1, 'active', ?, ?)
                """, id, tenantId, key, name, description, topology, spec, now, now);
    }

    public void insertTeamMember(UUID teamId, UUID agentId, UUID tenantId, String role,
                                 String delegationJson, int maxConcurrency, int order) {
        rls();
        jdbc.update("""
                INSERT INTO cp.team_member (team_id, agent_id, tenant_id, role, delegation,
                                            max_concurrency, member_order)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)
                """, teamId, agentId, tenantId, role, delegationJson, maxConcurrency, order);
    }

    public void deleteTeamMembers(UUID teamId) {
        rls();
        jdbc.update("DELETE FROM cp.team_member WHERE team_id = ?", teamId);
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
}
