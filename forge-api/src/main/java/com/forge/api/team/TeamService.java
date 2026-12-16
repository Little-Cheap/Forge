package com.forge.api.team;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.api.agent.AgentRows;
import com.forge.api.agent.AgentRoles;
import com.forge.api.agent.AgentSpec;
import com.forge.api.agent.AgentTeamStore;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.agent.AgentDefinitionView;
import com.forge.contracts.team.CreateTeamRequest;
import com.forge.contracts.team.TeamDefinitionView;
import com.forge.contracts.team.TeamMemberDefinitionView;
import com.forge.contracts.team.TeamMemberRequest;
import com.forge.contracts.team.TeamMemberView;
import com.forge.contracts.team.TeamView;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 团队编排：supervisor（协调者 + 成员 + 汇总）与 pipeline（固定阶段串行）。
 * 成员必须引用同租户已发布 Agent；团队授权不能放大成员 Agent 自身权限。
 */
@Service
public class TeamService {

    private static final int MAX_MEMBERS = 6;

    private final AgentTeamStore store;
    private final ObjectMapper json;

    public TeamService(AgentTeamStore store, ObjectMapper json) {
        this.store = store;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<TeamView> list() {
        TenantContextHolder.require();
        return store.listTeams().stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public TeamView detail(UUID teamId) {
        TenantContextHolder.require();
        return toView(requireTeam(teamId));
    }

    @Transactional
    public TeamView create(CreateTeamRequest request) {
        TenantContext context = requireManage();
        if (store.findTeamByKey(request.key()) != null) {
            throw ForgeException.badRequest("TEAM_KEY_EXISTS", "团队 key 已存在：" + request.key());
        }
        List<TeamMemberRequest> members = request.members() == null ? List.of() : request.members();
        if (members.isEmpty()) {
            throw ForgeException.badRequest("TEAM_MEMBERS_REQUIRED", "团队至少需要一个成员");
        }
        if (members.size() > MAX_MEMBERS) {
            throw ForgeException.badRequest("TEAM_MEMBERS_TOO_MANY",
                    "团队成员不能超过 " + MAX_MEMBERS + " 个");
        }
        String topology = request.topology();
        if (!"supervisor".equals(topology) && !"pipeline".equals(topology)) {
            throw ForgeException.badRequest("TEAM_TOPOLOGY_INVALID", "拓扑只能是 supervisor/pipeline");
        }

        Map<UUID, AgentRows.AgentRefRow> refs = new LinkedHashMap<>();
        for (TeamMemberRequest member : members) {
            UUID agentId = parseAgentId(member.agentId());
            if (refs.containsKey(agentId)) {
                throw ForgeException.badRequest("TEAM_MEMBER_DUPLICATED",
                        "成员 Agent 重复：" + member.agentId());
            }
            refs.put(agentId, requireRunnableAgent(agentId));
        }

        UUID coordinatorId = null;
        if ("supervisor".equals(topology)) {
            if (request.coordinatorAgentId() == null || request.coordinatorAgentId().isBlank()) {
                throw ForgeException.badRequest("TEAM_COORDINATOR_REQUIRED",
                        "supervisor 拓扑必须指定协调者 Agent");
            }
            coordinatorId = parseAgentId(request.coordinatorAgentId());
            requireRunnableAgent(coordinatorId);
        }

        UUID teamId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("coordinatorAgentId", coordinatorId == null ? null : coordinatorId.toString());
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxDepth", 2);
        limits.put("maxMembers", MAX_MEMBERS);
        limits.put("maxWallClockSeconds", request.maxWallClockSeconds() == null
                ? 300 : request.maxWallClockSeconds());
        limits.put("maxTokensPerRun", request.maxTokensPerRun() == null
                ? 60000 : request.maxTokensPerRun());
        spec.put("limits", limits);
        Map<String, Object> synthesis = new LinkedHashMap<>();
        synthesis.put("strategy", request.synthesisStrategy() == null
                ? ("supervisor".equals(topology) ? "coordinator-summary" : "last-stage")
                : request.synthesisStrategy());
        spec.put("synthesis", synthesis);

        store.insertTeam(teamId, context.tenantId(), request.key(), request.name(),
                request.description(), topology, write(spec), now);
        int order = 0;
        for (TeamMemberRequest member : members) {
            UUID agentId = parseAgentId(member.agentId());
            String delegation = member.delegation() == null ? "sync" : member.delegation();
            Map<String, Object> delegationSpec = new LinkedHashMap<>();
            delegationSpec.put("mode", delegation);
            store.insertTeamMember(teamId, agentId, context.tenantId(), member.role(),
                    write(delegationSpec), member.maxConcurrency() == null ? 1 : member.maxConcurrency(),
                    order);
            order += 1;
        }
        return toView(requireTeam(teamId));
    }

    @Transactional(readOnly = true)
    public AgentDefinitionView agentDefinition(UUID agentId) {
        TenantContextHolder.require();
        return toAgentDefinition(requireRunnableAgent(agentId));
    }

    @Transactional(readOnly = true)
    public TeamDefinitionView definition(UUID teamId) {
        TenantContextHolder.require();
        TeamRows.TeamRow team = requireTeam(teamId);
        Map<String, Object> spec = readSpec(team.spec());
        AgentDefinitionView coordinator = null;
        Object coordinatorId = spec.get("coordinatorAgentId");
        if (coordinatorId != null && !String.valueOf(coordinatorId).isBlank()) {
            coordinator = toAgentDefinition(requireRunnableAgent(UUID.fromString(String.valueOf(coordinatorId))));
        }
        List<TeamMemberDefinitionView> members = new ArrayList<>();
        int order = 0;
        for (TeamRows.MemberRow row : store.listMembers(teamId)) {
            members.add(new TeamMemberDefinitionView(toAgentDefinition(requireRunnableAgent(row.agentId())),
                    row.role(), delegationMode(row.delegation()), row.maxConcurrency(), order));
            order += 1;
        }
        if ("supervisor".equals(team.topology()) && coordinator == null) {
            throw new ForgeException("TEAM_COORDINATOR_MISSING", org.springframework.http.HttpStatus.CONFLICT,
                    "团队缺少可运行的协调者 Agent");
        }
        return new TeamDefinitionView(team.id().toString(), team.key(), team.name(), team.topology(),
                team.version(), coordinator, members, spec);
    }

    private TeamView toView(TeamRows.TeamRow row) {
        Map<String, Object> spec = readSpec(row.spec());
        Map<String, Object> limits = AgentSpec.asMap(spec.get("limits"));
        Map<String, Object> synthesis = AgentSpec.asMap(spec.get("synthesis"));
        String coordinatorId = spec.get("coordinatorAgentId") == null
                ? null : String.valueOf(spec.get("coordinatorAgentId"));
        String coordinatorName = null;
        if (coordinatorId != null && !coordinatorId.isBlank()) {
            AgentRows.AgentRefRow ref = store.findAgentRef(UUID.fromString(coordinatorId));
            coordinatorName = ref == null ? null : ref.name();
        }
        List<TeamMemberView> members = store.listMembers(row.id()).stream()
                .map(member -> new TeamMemberView(member.agentId().toString(), member.agentKey(),
                        member.agentName(), member.role(), delegationMode(member.delegation()),
                        member.maxConcurrency(), member.agentStatus(), member.publishedVersion()))
                .toList();
        return new TeamView(row.id().toString(), row.key(), row.name(), row.description(), row.topology(),
                row.status(), row.version(), coordinatorId, coordinatorName, members,
                AgentSpec.intOf(limits, "maxWallClockSeconds", null),
                AgentSpec.intOf(limits, "maxTokensPerRun", null),
                synthesis.get("strategy") == null ? null : String.valueOf(synthesis.get("strategy")),
                row.createdAt(), row.updatedAt());
    }

    private AgentDefinitionView toAgentDefinition(AgentRows.AgentRefRow ref) {
        if (ref.publishedVersionId() == null || ref.publishedSpec() == null) {
            throw new ForgeException("AGENT_VERSION_NOT_PUBLISHED", org.springframework.http.HttpStatus.CONFLICT,
                    "Agent 尚未发布：" + ref.key());
        }
        Map<String, Object> document = readDocument(ref.publishedSpec());
        return new AgentDefinitionView(ref.id().toString(), ref.key(), ref.name(),
                ref.publishedVersionId().toString(), ref.publishedVersion(),
                "active".equals(ref.status()) ? "active" : ref.status(),
                AgentSpec.asMap(document.get("spec")));
    }

    private AgentRows.AgentRefRow requireRunnableAgent(UUID agentId) {
        AgentRows.AgentRefRow ref = store.findAgentRef(agentId);
        if (ref == null) {
            throw ForgeException.badRequest("TEAM_AGENT_NOT_FOUND", "Agent 不存在或不属于当前租户");
        }
        if (!"active".equals(ref.status())) {
            throw ForgeException.badRequest("TEAM_AGENT_ARCHIVED", "Agent 已归档：" + ref.key());
        }
        if (ref.publishedVersionId() == null) {
            throw ForgeException.badRequest("TEAM_AGENT_NOT_PUBLISHED", "Agent 尚未发布：" + ref.key());
        }
        return ref;
    }

    private TeamRows.TeamRow requireTeam(UUID teamId) {
        TeamRows.TeamRow row = store.findTeam(teamId);
        if (row == null) {
            throw ForgeException.notFound("TEAM_NOT_FOUND", "团队不存在或不属于当前租户");
        }
        return row;
    }

    private TenantContext requireManage() {
        TenantContext context = TenantContextHolder.require();
        AgentRoles.requireManage(context);
        return context;
    }

    private static UUID parseAgentId(String value) {
        try {
            return UUID.fromString(value);
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest("TEAM_AGENT_NOT_FOUND", "Agent ID 不合法：" + value);
        }
    }

    private Map<String, Object> readDocument(String specJson) {
        if (specJson == null || specJson.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(specJson, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            throw ForgeException.internal("TEAM_SPEC_CORRUPTED", "团队/Agent 定义损坏，无法解析", ex);
        }
    }

    private Map<String, Object> readSpec(String specJson) {
        // cp.team.spec 直接存储协调者/限额/汇总策略对象，不再套一层 spec。
        return readDocument(specJson);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal("TEAM_SPEC_SERIALIZE_FAILED", "团队定义无法序列化", ex);
        }
    }

    private static String delegationMode(String delegationJson) {
        if (delegationJson == null || delegationJson.isBlank()) {
            return "sync";
        }
        try {
            Object value = new ObjectMapper().readValue(delegationJson, Map.class).get("mode");
            return value == null ? "sync" : String.valueOf(value);
        } catch (Exception ex) {
            return "sync";
        }
    }
}
