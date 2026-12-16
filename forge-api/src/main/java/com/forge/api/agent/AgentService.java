package com.forge.api.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.agent.AgentDetailView;
import com.forge.contracts.agent.AgentTemplateView;
import com.forge.contracts.agent.AgentView;
import com.forge.contracts.agent.AgentVersionView;
import com.forge.contracts.agent.CreateAgentBatchRequest;
import com.forge.contracts.agent.CreateAgentRequest;
import com.forge.contracts.agent.UpdateAgentRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Agent 定义、版本发布与模板批量创建。写操作要求租户管理员或 Agent 开发者。 */
@Service
public class AgentService {

    private static final int MAX_BATCH = 10;

    private final AgentTeamStore store;
    private final AgentTemplates templates;
    private final ObjectMapper json;

    public AgentService(AgentTeamStore store, AgentTemplates templates, ObjectMapper json) {
        this.store = store;
        this.templates = templates;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<AgentTemplateView> templates() {
        return templates.list();
    }

    @Transactional(readOnly = true)
    public List<AgentView> list() {
        requireTenant();
        return store.listAgents().stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public AgentDetailView detail(UUID agentId) {
        requireTenant();
        AgentRows.AgentRow row = requireAgent(agentId);
        List<AgentVersionView> versions = store.listVersions(agentId).stream()
                .map(version -> new AgentVersionView(version.id().toString(), version.agentId().toString(),
                        version.version(), version.status(), readSpec(version.spec()), version.changelog(),
                        value(version.createdBy()), version.createdAt(), version.publishedAt()))
                .toList();
        return new AgentDetailView(toView(row), versions);
    }

    @Transactional
    public AgentDetailView create(CreateAgentRequest request) {
        TenantContext context = requireManage();
        if (store.findAgentByKey(request.key()) != null) {
            throw ForgeException.badRequest("AGENT_KEY_EXISTS", "Agent key 已存在：" + request.key());
        }
        AgentTemplateView template = request.templateKey() == null
                ? null : templates.require(request.templateKey());
        Map<String, Object> document = AgentSpecValidator.build(request, template);
        UUID agentId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID owner = context.userId() == null ? new UUID(0L, 0L) : context.userId();
        Map<String, Object> spec = AgentSpec.asMap(document.get("spec"));
        String visibility = String.valueOf(AgentSpec.asMap(spec.get("permissions"))
                .getOrDefault("visibility", "tenant"));
        store.insertAgent(agentId, context.tenantId(), request.key(), request.name(),
                request.description(), owner, visibility, request.templateKey(), now);
        store.insertVersion(versionId, agentId, context.tenantId(), 1, write(document),
                request.changelog() == null ? "初始版本" : request.changelog(), owner, now);
        store.setCurrentVersion(agentId, versionId, now);
        return detail(agentId);
    }

    @Transactional
    public List<AgentView> batchCreate(CreateAgentBatchRequest request) {
        TenantContext context = requireManage();
        AgentTemplateView template = templates.require(request.templateKey());
        int count = request.count() == null ? 1 : request.count();
        if (count < 1 || count > MAX_BATCH) {
            throw ForgeException.badRequest("AGENT_BATCH_SIZE_INVALID",
                    "单批创建数量必须在 1 到 " + MAX_BATCH + " 之间");
        }
        List<String> keys = new ArrayList<>();
        for (int index = 1; index <= count; index += 1) {
            String key = request.keyPrefix() + "-" + index;
            if (!AgentSpecValidator.validKey(key)) {
                throw ForgeException.badRequest("AGENT_KEY_INVALID", "批量生成的 key 不合法：" + key);
            }
            if (store.findAgentByKey(key) != null) {
                throw ForgeException.badRequest("AGENT_KEY_EXISTS", "Agent key 已存在：" + key);
            }
            keys.add(key);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID owner = context.userId() == null ? new UUID(0L, 0L) : context.userId();
        List<UUID> created = new ArrayList<>();
        for (int index = 1; index <= count; index += 1) {
            String key = keys.get(index - 1);
            String name = request.namePrefix() + " " + index;
            CreateAgentRequest item = new CreateAgentRequest(key, name,
                    request.description() == null ? template.description() : request.description(),
                    template.key(), request.modelAlias(), null, null, null, null, null,
                    null, null, null, null, null, null, "模板 " + template.key() + " 批量生成");
            Map<String, Object> document = AgentSpecValidator.build(item, template);
            Map<String, Object> spec = AgentSpec.asMap(document.get("spec"));
            String visibility = String.valueOf(AgentSpec.asMap(spec.get("permissions"))
                    .getOrDefault("visibility", "tenant"));
            UUID agentId = UUID.randomUUID();
            UUID versionId = UUID.randomUUID();
            store.insertAgent(agentId, context.tenantId(), key, name, item.description(), owner,
                    visibility, template.key(), now);
            store.insertVersion(versionId, agentId, context.tenantId(), 1, write(document),
                    item.changelog(), owner, now);
            store.setCurrentVersion(agentId, versionId, now);
            created.add(agentId);
        }
        return created.stream().map(id -> toView(requireAgent(id))).toList();
    }

    @Transactional
    public AgentDetailView update(UUID agentId, UpdateAgentRequest request) {
        requireManage();
        AgentRows.AgentRow agent = requireAgent(agentId);
        String status = request.status();
        if (status != null && !"active".equals(status) && !"archived".equals(status)) {
            throw ForgeException.badRequest("AGENT_STATUS_INVALID", "状态只能是 active/archived");
        }
        store.updateAgent(agentId, request.name(), request.description(), status,
                request.visibility(), OffsetDateTime.now(ZoneOffset.UTC));
        return detail(agentId);
    }

    AgentRows.AgentRow requireAgent(UUID agentId) {
        AgentRows.AgentRow row = store.findAgent(agentId);
        if (row == null) {
            throw ForgeException.notFound("AGENT_NOT_FOUND", "Agent 不存在或不属于当前租户");
        }
        return row;
    }

    Map<String, Object> readDocument(String specJson) {
        if (specJson == null || specJson.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(specJson, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            throw ForgeException.internal("AGENT_SPEC_CORRUPTED", "Agent 定义损坏，无法解析", ex);
        }
    }

    Map<String, Object> readSpec(String specJson) {
        return AgentSpec.asMap(readDocument(specJson).get("spec"));
    }

    private AgentView toView(AgentRows.AgentRow row) {
        Map<String, Object> spec = readSpec(row.currentSpec());
        Map<String, Object> knowledge = AgentSpec.asMap(spec.get("knowledge"));
        Map<String, Object> limits = AgentSpec.asMap(spec.get("limits"));
        List<String> tools = AgentSpec.asListOfMaps(spec.get("tools")).stream()
                .map(tool -> String.valueOf(tool.get("ref"))).toList();
        return new AgentView(
                row.id().toString(),
                row.key(),
                row.name(),
                row.description(),
                row.status(),
                row.visibility(),
                row.templateKey(),
                AgentSpec.modelAlias(spec),
                row.publishedVersion() == null ? row.currentVersion() : row.publishedVersion(),
                row.currentVersionStatus(),
                value(row.ownerId()),
                tools,
                AgentSpec.asStringList(knowledge.get("kbRefs")),
                AgentSpec.intOf(limits, "maxTurns", null),
                AgentSpec.intOf(limits, "timeoutSeconds", null),
                row.createdAt(),
                row.updatedAt());
    }

    private TenantContext requireTenant() {
        return TenantContextHolder.require();
    }

    private TenantContext requireManage() {
        TenantContext context = requireTenant();
        AgentRoles.requireManage(context);
        return context;
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal("AGENT_SPEC_SERIALIZE_FAILED", "Agent 定义无法序列化", ex);
        }
    }

    private static String value(Object value) {
        return value == null ? null : value.toString();
    }
}
