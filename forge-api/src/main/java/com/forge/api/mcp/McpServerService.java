package com.forge.api.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.EgressGuard;
import com.forge.common.mcp.JsonSchemaValidator;
import com.forge.common.mcp.McpProtocolClient;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.util.Hashes;
import com.forge.contracts.mcp.McpDtos.CreateMcpServerRequest;
import com.forge.contracts.mcp.McpDtos.McpServerView;
import com.forge.contracts.mcp.McpDtos.McpToolView;
import com.forge.contracts.mcp.McpDtos.ToolPolicyView;
import com.forge.contracts.mcp.McpDtos.UpdateMcpServerRequest;
import com.forge.contracts.mcp.McpDtos.UpdateMcpToolRequest;
import com.forge.contracts.mcp.McpDtos.UpsertToolPolicyRequest;
import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * MCP 连接器注册、工具目录发现、启停与健康检查。
 *
 * <p>注册时校验端点/出网白名单/鉴权材料；发现时拉取 tools/list、校验 schema 并落快照。
 * 外部 schema 变更不会自动生效为已发布版本，控制台需重新发现并查看变更。
 */
@Service
public class McpServerService {

    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9-]{1,31}$");
    private static final List<String> AUTH_TYPES = List.of(
            "none", "bearer", "api_key", "oauth2_client_credentials");

    private final McpStore store;
    private final McpCredentialService credentials;
    private final McpProtocolClient client;
    private final ObjectMapper json;
    private final ForgeProperties properties;

    public McpServerService(McpStore store, McpCredentialService credentials, McpProtocolClient client,
                            ObjectMapper json, ForgeProperties properties) {
        this.store = store;
        this.credentials = credentials;
        this.client = client;
        this.json = json;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public List<McpServerView> list() {
        requireManage();
        return store.listServers().stream().map(this::toServerView).toList();
    }

    @Transactional(readOnly = true)
    public McpServerView detail(UUID id) {
        requireManage();
        return toServerView(requireServer(id));
    }

    @Transactional
    public McpServerView create(CreateMcpServerRequest request) {
        TenantContext tenant = requireManage();
        if (!KEY.matcher(request.key()).matches()) {
            throw ForgeException.badRequest("MCP_SERVER_KEY_INVALID", "服务 key 格式不合法");
        }
        if (store.findServerByKey(request.key()) != null) {
            throw ForgeException.badRequest("MCP_SERVER_KEY_EXISTS", "MCP 服务 key 已存在：" + request.key());
        }
        if (!AUTH_TYPES.contains(request.authType())) {
            throw ForgeException.badRequest("MCP_AUTH_TYPE_INVALID", "不支持的鉴权方式");
        }
        String endpoint = normalizeEndpoint(request.endpoint());
        List<String> allowedHosts = allowedHosts(endpoint, request.allowedHosts());
        requireEgress(endpoint, allowedHosts);
        McpCredentialService.SavedCredential saved = credentials.saveSecret(tenant, request.key(),
                request.authType(), request.secret(), request.authConfig());
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        store.insertServer(id, tenant.tenantId(), request.key(), request.name(), request.transport(),
                endpoint, request.authType(), saved.credentialId() == null ? null
                        : saved.credentialId().toString(), write(saved.authConfig()),
                risk(request.riskLevel()), "draft", allowedHosts.toArray(new String[0]),
                write(limits(request.limits())), userId(tenant), now);
        if (Boolean.TRUE.equals(request.discoverOnCreate())) {
            discover(id);
        }
        return detail(id);
    }

    @Transactional
    public McpServerView update(UUID id, UpdateMcpServerRequest request) {
        TenantContext tenant = requireManage();
        McpStore.ServerRow server = requireServer(id);
        String authType = value(request.authType(), server.authType());
        if (!AUTH_TYPES.contains(authType)) {
            throw ForgeException.badRequest("MCP_AUTH_TYPE_INVALID", "不支持的鉴权方式");
        }
        String endpoint = normalizeEndpoint(value(request.endpoint(), server.endpoint()));
        List<String> allowedHosts = request.allowedHosts() == null
                ? Arrays.asList(server.allowedHosts()) : normalizeHosts(request.allowedHosts());
        allowedHosts = allowedHosts.isEmpty() ? allowedHosts(endpoint, null) : allowedHosts;
        requireEgress(endpoint, allowedHosts);
        if (!"none".equals(authType) && server.secretRef() == null
                && (request.secret() == null || request.secret().isBlank())) {
            throw ForgeException.badRequest("MCP_SECRET_REQUIRED", "该鉴权方式必须提交 secret");
        }
        String secretRefValue = server.secretRef();
        Map<String, Object> authConfig = request.authConfig() == null
                ? readMap(server.authConfig()) : request.authConfig();
        if (!"none".equals(authType) && request.secret() != null && !request.secret().isBlank()) {
            if (secretRefValue == null) {
                McpCredentialService.SavedCredential saved = credentials.saveSecret(tenant, server.key(),
                        authType, request.secret(), authConfig);
                secretRefValue = saved.credentialId().toString();
                authConfig = saved.authConfig();
            } else {
                McpCredentialService.SavedCredential saved = credentials.rotate(tenant,
                        UUID.fromString(secretRefValue), authType, request.secret(), authConfig);
                authConfig = saved.authConfig();
            }
        }
        if ("none".equals(authType)) {
            secretRefValue = null;
        }
        store.updateServer(id, request.name(), request.transport(), endpoint, authType, secretRefValue,
                write(authConfig), request.riskLevel(), allowedHosts.toArray(new String[0]),
                request.limits() == null ? null : write(limits(request.limits())), userId(tenant),
                OffsetDateTime.now(ZoneOffset.UTC));
        return detail(id);
    }

    @Transactional
    public McpServerView discover(UUID id) {
        TenantContext tenant = requireManage();
        McpStore.ServerRow server = requireServer(id);
        Map<String, String> headers = credentials.authHeaders(tenant, server);
        requireEgress(server.endpoint(), Arrays.asList(server.allowedHosts()));
        List<McpProtocolClient.McpToolDefinition> tools;
        try {
            tools = client.listTools(server.transport(), server.endpoint(), headers, requestTimeout());
        } catch (RuntimeException ex) {
            throw new ForgeException("MCP_DISCOVER_FAILED",
                    org.springframework.http.HttpStatus.BAD_GATEWAY,
                    "拉取 tools/list 失败：" + safe(ex.getMessage()));
        }
        if (tools.isEmpty()) {
            throw new ForgeException("MCP_TOOLS_EMPTY", org.springframework.http.HttpStatus.BAD_GATEWAY,
                    "MCP Server 未返回任何工具");
        }
        List<String> names = new ArrayList<>();
        for (McpProtocolClient.McpToolDefinition tool : tools) {
            if (!TOOL_NAME.matcher(tool.name()).matches()) {
                throw ForgeException.badRequest("MCP_TOOL_NAME_INVALID",
                        "工具名不合法：" + tool.name());
            }
            names.add(tool.name());
            JsonSchemaValidator.Result schema = JsonSchemaValidator.validateSchema(tool.inputSchema());
            if (!schema.valid()) {
                throw ForgeException.badRequest("MCP_TOOL_SCHEMA_INVALID",
                        "工具 " + tool.name() + " inputSchema 不合法：" + String.join("；", schema.errors()));
            }
            List<String> warnings = new ArrayList<>(schema.warnings());
            String description = tool.description() == null ? "" : tool.description();
            if (description.isBlank()) {
                description = "MCP 工具 " + tool.name();
            }
            if (description.length() > 1024) {
                description = description.substring(0, 1024);
                warnings.add("描述超过 1024 字符，已截断");
            }
            String risk = inferRisk(tool);
            String defaultPolicy = inferDefaultPolicy(tool);
            String inputSchema = write(tool.inputSchema());
            String outputSchema = tool.outputSchema() == null ? null : write(tool.outputSchema());
            store.upsertTool(UUID.randomUUID(), id, tenant.tenantId(), tool.name(), description,
                    inputSchema, outputSchema, risk, defaultPolicy,
                    Hashes.sha256Hex(Hashes.canonicalJson(tool.inputSchema())), write(warnings), true);
        }
        store.disableMissingTools(id, names);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        store.updateServerHealth(id, write(Map.of("status", "healthy", "toolCount", names.size(),
                "checkedAt", now.toString(), "latencyMs", 0)), null, now);
        return detail(id);
    }

    @Transactional
    public McpServerView test(UUID id) {
        TenantContext tenant = requireManage();
        McpStore.ServerRow server = requireServer(id);
        Map<String, String> headers = credentials.authHeaders(tenant, server);
        requireEgress(server.endpoint(), Arrays.asList(server.allowedHosts()));
        McpProtocolClient.McpHealth health = client.health(server.transport(), server.endpoint(),
                headers, requestTimeout());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", health.healthy() ? "healthy" : "unhealthy");
        body.put("checkedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        body.put("latencyMs", health.latencyMs());
        body.put("toolCount", health.toolCount());
        if (health.error() != null) {
            body.put("error", safe(health.error()));
        }
        store.updateServerHealth(id, write(body), health.error(), OffsetDateTime.now(ZoneOffset.UTC));
        return detail(id);
    }

    @Transactional
    public McpServerView publish(UUID id) {
        requireManage();
        McpStore.ServerRow server = requireServer(id);
        long toolCount = store.listTools(id).stream().filter(McpStore.ToolRow::enabled).count();
        if (toolCount == 0) {
            throw ForgeException.badRequest("MCP_SERVER_NO_TOOLS", "请先发现并确认至少一个工具");
        }
        store.updateServerStatus(id, "published");
        return detail(id);
    }

    @Transactional
    public McpServerView enable(UUID id) {
        requireManage();
        requireServer(id);
        store.updateServerStatus(id, "published");
        return detail(id);
    }

    @Transactional
    public McpServerView disable(UUID id) {
        requireManage();
        requireServer(id);
        store.updateServerStatus(id, "disabled");
        return detail(id);
    }

    @Transactional(readOnly = true)
    public List<McpToolView> tools(UUID serverId) {
        requireManage();
        List<McpStore.ToolRow> rows = serverId == null ? store.listAllTools() : store.listTools(serverId);
        return rows.stream().map(this::toToolView).toList();
    }

    @Transactional
    public McpToolView updateTool(UUID toolId, UpdateMcpToolRequest request) {
        requireManage();
        McpStore.ToolRow tool = store.findTool(toolId);
        if (tool == null) {
            throw ForgeException.notFound("MCP_TOOL_NOT_FOUND", "工具不存在或不属于当前租户");
        }
        store.updateTool(toolId, request.description(), request.riskLevel(), request.defaultPolicy(),
                request.enabled());
        return toToolView(store.findTool(toolId));
    }

    @Transactional(readOnly = true)
    public List<ToolPolicyView> listPolicies() {
        requireManage();
        return store.listPolicies().stream().map(this::toPolicyView).toList();
    }

    @Transactional
    public ToolPolicyView upsertPolicy(UpsertToolPolicyRequest request) {
        TenantContext tenant = requireManage();
        String subjectId = request.subjectId();
        if ("tenant".equals(request.subjectType())) {
            subjectId = tenant.tenantId().toString();
        }
        if (subjectId == null || subjectId.isBlank()) {
            throw ForgeException.badRequest("TOOL_POLICY_SUBJECT_REQUIRED",
                    "agent/team/user/role 策略必须提供 subjectId");
        }
        if ("agent".equals(request.subjectType()) || "team".equals(request.subjectType())) {
            try {
                UUID.fromString(subjectId);
            } catch (RuntimeException ex) {
                throw ForgeException.badRequest("TOOL_POLICY_SUBJECT_INVALID",
                        "agent/team 的 subjectId 必须是 UUID");
            }
        }
        String toolRef = request.toolRef().trim();
        if (!toolRef.equals("*")
                && !toolRef.matches("^mcp\\.[a-z][a-z0-9-]*\\.[A-Za-z0-9_.-]{1,64}$")
                && !toolRef.matches("^builtin\\.[a-z][a-z0-9_.-]{1,63}$")) {
            throw ForgeException.badRequest("TOOL_POLICY_TOOL_REF_INVALID",
                    "toolRef 必须是 *、mcp.server.tool 或 builtin.name");
        }
        store.upsertPolicy(UUID.randomUUID(), tenant.tenantId(), request.subjectType(), subjectId,
                toolRef, request.decision(), write(request.constraints() == null ? Map.of() : request.constraints()));
        String savedSubjectId = subjectId;
        return store.listPolicies().stream()
                .filter(row -> row.subjectType().equals(request.subjectType())
                        && row.subjectId().equals(savedSubjectId) && row.toolRef().equals(toolRef))
                .findFirst().map(this::toPolicyView)
                .orElseThrow(() -> ForgeException.internal("TOOL_POLICY_SAVE_FAILED", "策略保存失败", null));
    }

    @Transactional
    public void deletePolicy(UUID policyId) {
        requireManage();
        store.deletePolicy(policyId);
    }

    // ---------------------------------------------------------------- 视图与校验

    private McpServerView toServerView(McpStore.ServerRow row) {
        return new McpServerView(
                row.id().toString(), row.key(), row.name(), row.transport(), row.endpoint(),
                row.authType(), row.secretRef(),
                credentials.masked(row), readMap(row.authConfig()), row.riskLevel(), row.status(),
                Arrays.asList(row.allowedHosts()), readMap(row.limits()), readMap(row.health()),
                row.toolCount(), row.lastTestedAt(), row.lastError(), row.createdAt(), row.updatedAt());
    }

    private McpToolView toToolView(McpStore.ToolRow row) {
        return new McpToolView(
                row.id().toString(), row.serverId().toString(), row.serverKey(), row.name(),
                row.fullName(), row.description(), readMap(row.inputSchema()), readMap(row.outputSchema()),
                row.riskLevel(), row.defaultPolicy(), row.schemaHash(), readList(row.schemaWarnings()),
                row.enabled(), row.createdAt());
    }

    private ToolPolicyView toPolicyView(McpStore.PolicyRow row) {
        return new ToolPolicyView(row.id().toString(), row.subjectType(), row.subjectId(), row.toolRef(),
                row.decision(), readMap(row.constraints()), row.createdAt(), row.updatedAt());
    }

    private McpStore.ServerRow requireServer(UUID id) {
        McpStore.ServerRow row = store.findServer(id);
        if (row == null) {
            throw ForgeException.notFound("MCP_SERVER_NOT_FOUND", "MCP 服务不存在或不属于当前租户");
        }
        return row;
    }

    private TenantContext requireManage() {
        TenantContext context = TenantContextHolder.require();
        McpRoles.requireManage(context);
        return context;
    }

    private void requireEgress(String endpoint, List<String> allowedHosts) {
        EgressGuard.Decision decision = EgressGuard.validate(endpoint, allowedHosts, allowLocal());
        if (!decision.allowed()) {
            throw new ForgeException("EGRESS_BLOCKED", org.springframework.http.HttpStatus.FORBIDDEN,
                    "出网策略拒绝：" + decision.reason());
        }
    }

    private boolean allowLocal() {
        return "local".equals(properties.env()) && properties.mcp().allowLocalEndpoints();
    }

    private String normalizeEndpoint(String endpoint) {
        try {
            URI uri = URI.create(endpoint.trim());
            if (uri.getHost() == null || uri.getScheme() == null) {
                throw new IllegalArgumentException();
            }
            if (uri.getUserInfo() != null) {
                throw new IllegalArgumentException();
            }
            return uri.toString();
        } catch (RuntimeException ex) {
            throw ForgeException.badRequest("MCP_ENDPOINT_INVALID", "endpoint 必须是合法 URL 且不能包含用户信息");
        }
    }

    private List<String> allowedHosts(String endpoint, List<String> provided) {
        List<String> hosts = provided == null ? List.of() : normalizeHosts(provided);
        if (!hosts.isEmpty()) {
            return hosts;
        }
        String host = URI.create(endpoint).getHost();
        return List.of(host.toLowerCase(Locale.ROOT));
    }

    private List<String> normalizeHosts(List<String> hosts) {
        if (hosts == null) {
            return List.of();
        }
        return hosts.stream().filter(host -> host != null && !host.isBlank())
                .map(host -> host.trim().toLowerCase(Locale.ROOT)).distinct().toList();
    }

    private String inferRisk(McpProtocolClient.McpToolDefinition tool) {
        if (tool.destructive()) {
            return "high";
        }
        if (tool.readOnly()) {
            return "low";
        }
        return "medium";
    }

    private String inferDefaultPolicy(McpProtocolClient.McpToolDefinition tool) {
        if (tool.destructive()) {
            return "approval";
        }
        return tool.readOnly() ? "allow" : "approval";
    }

    private String risk(String value) {
        if (value == null || value.isBlank()) {
            return "medium";
        }
        if (!List.of("low", "medium", "high", "critical").contains(value)) {
            throw ForgeException.badRequest("MCP_RISK_INVALID", "风险等级不合法");
        }
        return value;
    }

    private Map<String, Object> limits(Map<String, Object> provided) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("timeoutSeconds", 30);
        result.put("maxResultBytes", 262144);
        result.put("maxRetries", 2);
        if (provided != null) {
            result.putAll(provided);
        }
        int timeout = number(result.get("timeoutSeconds"), 30);
        if (timeout < 1 || timeout > 120) {
            throw ForgeException.badRequest("MCP_LIMIT_INVALID", "timeoutSeconds 必须在 1-120 之间");
        }
        int maxBytes = number(result.get("maxResultBytes"), 262144);
        if (maxBytes < 1024 || maxBytes > 1048576) {
            throw ForgeException.badRequest("MCP_LIMIT_INVALID", "maxResultBytes 必须在 1KB-1MB 之间");
        }
        result.put("timeoutSeconds", timeout);
        result.put("maxResultBytes", maxBytes);
        return result;
    }

    private int number(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private Duration requestTimeout() {
        return Duration.ofSeconds(Math.max(2, properties.mcp().requestTimeoutSeconds()));
    }

    private UUID userId(TenantContext tenant) {
        return tenant.userId() == null ? new UUID(0L, 0L) : tenant.userId();
    }

    private String value(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String safe(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal("MCP_SERIALIZE_FAILED", "MCP 配置序列化失败", ex);
        }
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private List<String> readList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(value, new TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }
}
