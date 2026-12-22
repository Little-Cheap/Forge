package com.forge.api.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.api.agent.AgentRoles;
import com.forge.api.workflow.WorkflowSpecValidator.Result;
import com.forge.api.workflow.WorkflowSpecValidator.TriggerDef;
import com.forge.api.workflow.WorkflowStore.MatchRow;
import com.forge.api.workflow.WorkflowStore.TriggerRow;
import com.forge.api.workflow.WorkflowStore.VersionRow;
import com.forge.api.workflow.WorkflowStore.WorkflowRow;
import com.forge.common.error.ApiFieldError;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.CredentialCipher;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.util.Hashes;
import com.forge.contracts.workflow.WorkflowDtos.CreateWorkflowRequest;
import com.forge.contracts.workflow.WorkflowDtos.CreateWorkflowVersionRequest;
import com.forge.contracts.workflow.WorkflowDtos.UpdateWorkflowRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowDefinitionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowDetailView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowIssue;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerMatchView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowValidationView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowVersionView;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowView;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 流程定义服务：草稿可编辑、发布后不可变（服务层 + 数据库触发器双重约束），
 * 触发器随版本保存，Webhook 密钥只存密文与掩码。
 */
@Service
public class WorkflowService {

    private final WorkflowStore store;
    private final WorkflowSpecValidator validator;
    private final CredentialCipher cipher;
    private final ObjectMapper json;

    public WorkflowService(WorkflowStore store, WorkflowSpecValidator validator,
                           CredentialCipher mcpCredentialCipher, ObjectMapper json) {
        this.store = store;
        this.validator = validator;
        this.cipher = mcpCredentialCipher;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<WorkflowView> list() {
        TenantContextHolder.require();
        return store.listWorkflows().stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public WorkflowDetailView detail(UUID workflowId) {
        TenantContextHolder.require();
        WorkflowRow workflow = requireWorkflow(workflowId);
        List<WorkflowVersionView> versions = store.listVersions(workflowId).stream()
                .map(this::toVersionView).toList();
        return new WorkflowDetailView(toView(workflow), versions);
    }

    @Transactional
    public WorkflowDetailView create(CreateWorkflowRequest request) {
        TenantContext context = requireManage();
        if (store.findWorkflowByKey(request.key()) != null) {
            throw ForgeException.badRequest("WORKFLOW_KEY_EXISTS", "工作流 key 已存在：" + request.key());
        }
        Result validation = validator.validate(request.spec(), Map.of());
        if (!validation.valid()) {
            throw invalid(validation.errors());
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID workflowId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID actor = actor(context);
        Map<String, Object> storedSpec = sanitizeSpec(request.spec());
        String specJson = write(storedSpec);
        String digest = digest(storedSpec);
        store.insertWorkflow(workflowId, context.tenantId(), request.key(), request.name(),
                request.description(), actor, now);
        store.insertVersion(versionId, context.tenantId(), workflowId, 1, specJson, digest,
                request.changelog() == null ? "初始版本" : request.changelog(), actor, now);
        replaceTriggers(workflowId, versionId, validation.triggers(), Map.of(), now);
        store.setCurrentVersion(workflowId, versionId, now);
        return detail(workflowId);
    }

    @Transactional
    public WorkflowDetailView update(UUID workflowId, UpdateWorkflowRequest request) {
        requireManage();
        WorkflowRow workflow = requireWorkflow(workflowId);
        if (request.name() == null && request.description() == null && request.status() == null) {
            return detail(workflowId);
        }
        store.updateWorkflow(workflowId, request.name(), request.description(), request.status(),
                OffsetDateTime.now(ZoneOffset.UTC));
        return detail(workflow.id());
    }

    @Transactional
    public WorkflowVersionView createVersion(UUID workflowId, CreateWorkflowVersionRequest request) {
        TenantContext context = requireManage();
        requireWorkflow(workflowId);
        VersionRow latest = store.latestVersion(workflowId);
        Map<String, Object> spec = request.spec() != null ? request.spec()
                : latest == null ? Map.of() : readMap(latest.spec());
        Map<String, TriggerRow> previous = triggersByKey(latest == null ? List.of() : store.listTriggers(latest.id()));
        Result validation = validator.validate(spec, secretFlags(previous));
        if (!validation.valid()) {
            throw invalid(validation.errors());
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int version = store.maxVersion(workflowId) + 1;
        UUID versionId = UUID.randomUUID();
        UUID actor = actor(context);
        Map<String, Object> storedSpec = sanitizeSpec(spec);
        String specJson = write(storedSpec);
        String digest = digest(storedSpec);
        store.insertVersion(versionId, context.tenantId(), workflowId, version, specJson, digest,
                request.changelog() == null ? "复制自 v" + (latest == null ? 1 : latest.version())
                        : request.changelog(), actor, now);
        replaceTriggers(workflowId, versionId, validation.triggers(), previous, now);
        store.setCurrentVersion(workflowId, versionId, now);
        return toVersionView(requireVersion(workflowId, version));
    }

    @Transactional
    public WorkflowVersionView updateVersion(UUID workflowId, int version,
                                             CreateWorkflowVersionRequest request) {
        requireManage();
        requireWorkflow(workflowId);
        VersionRow row = requireVersion(workflowId, version);
        if (!"draft".equals(row.status())) {
            throw new ForgeException("WORKFLOW_VERSION_IMMUTABLE", HttpStatus.CONFLICT,
                    "已发布版本不可修改，请创建新的草稿版本");
        }
        Map<String, Object> spec = request.spec() != null ? request.spec() : readMap(row.spec());
        Map<String, TriggerRow> previous = triggersByKey(store.listTriggers(row.id()));
        Result validation = validator.validate(spec, secretFlags(previous));
        if (!validation.valid()) {
            throw invalid(validation.errors());
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Map<String, Object> storedSpec = sanitizeSpec(spec);
        String specJson = write(storedSpec);
        String digest = digest(storedSpec);
        store.updateVersionSpec(row.id(), specJson, digest, request.changelog(), now);
        replaceTriggers(workflowId, row.id(), validation.triggers(), previous, now);
        return toVersionView(requireVersion(workflowId, version));
    }

    @Transactional(readOnly = true)
    public WorkflowValidationView validateVersion(UUID workflowId, int version) {
        TenantContextHolder.require();
        requireWorkflow(workflowId);
        VersionRow row = requireVersion(workflowId, version);
        Map<String, TriggerRow> previous = triggersByKey(store.listTriggers(row.id()));
        Result result = validator.validate(readMap(row.spec()), secretFlags(previous));
        return new WorkflowValidationView(result.valid(), result.errors(), result.warnings());
    }

    @Transactional
    public WorkflowVersionView publishVersion(UUID workflowId, int version) {
        requireManage();
        requireWorkflow(workflowId);
        VersionRow row = requireVersion(workflowId, version);
        if ("published".equals(row.status())) {
            throw new ForgeException("WORKFLOW_VERSION_ALREADY_PUBLISHED", HttpStatus.CONFLICT,
                    "该版本已发布");
        }
        if (!"draft".equals(row.status())) {
            throw new ForgeException("WORKFLOW_VERSION_IMMUTABLE", HttpStatus.CONFLICT,
                    "已废弃版本不可再次发布，请创建新的草稿版本");
        }
        Map<String, Object> spec = readMap(row.spec());
        Map<String, TriggerRow> previous = triggersByKey(store.listTriggers(row.id()));
        Result validation = validator.validate(spec, secretFlags(previous));
        if (!validation.valid()) {
            throw invalid(validation.errors());
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Map<String, Object> storedSpec = sanitizeSpec(spec);
        String specJson = write(storedSpec);
        store.publishVersion(row.id(), specJson, digest(storedSpec), now);
        store.deprecateOtherPublished(workflowId, row.id(), now);
        store.setPublishedVersion(workflowId, row.id(), now);
        for (TriggerRow trigger : store.listTriggers(row.id())) {
            if ("schedule".equals(trigger.type())) {
                OffsetDateTime next = WorkflowSchedules.nextRun(readMap(trigger.config()), now);
                store.updateTriggerNextRun(trigger.id(), next, null);
            }
        }
        return toVersionView(requireVersion(workflowId, version));
    }

    // ---------- 内部接口：运行时读取已发布定义 / 匹配触发器 / 领取到期定时任务 ----------

    @Transactional(readOnly = true)
    public WorkflowDefinitionView definition(UUID workflowId) {
        WorkflowRow workflow = requireWorkflow(workflowId);
        VersionRow version = store.publishedVersion(workflowId);
        if (version == null) {
            throw ForgeException.notFound("WORKFLOW_NOT_PUBLISHED", "工作流尚未发布");
        }
        return new WorkflowDefinitionView(workflow.id().toString(), workflow.key(), workflow.name(),
                version.id().toString(), version.version(), version.specDigest(),
                readMap(version.spec()), store.listTriggers(version.id()).stream()
                .map(this::toTriggerView).toList());
    }

    @Transactional(readOnly = true)
    public List<WorkflowTriggerMatchView> matchTriggers(String triggerType, String channel,
                                                       String eventType) {
        if (triggerType == null || triggerType.isBlank()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT, "triggerType 不能为空");
        }
        List<WorkflowTriggerMatchView> result = new ArrayList<>();
        for (MatchRow row : store.listPublishedTriggersByType(triggerType)) {
            Map<String, Object> config = readMap(row.config());
            if ("channel".equals(triggerType)) {
                String expectedChannel = WorkflowSpecValidator.string(config.get("channel"));
                String expectedEvent = WorkflowSpecValidator.string(config.get("eventType"));
                boolean channelMatch = expectedChannel == null || "any".equals(expectedChannel)
                        || expectedChannel.equals(channel);
                boolean eventMatch = expectedEvent == null || "*".equals(expectedEvent)
                        || expectedEvent.equals(eventType);
                if (!channelMatch || !eventMatch) {
                    continue;
                }
            }
            result.add(toMatchView(row, config, null));
        }
        return result;
    }

    @Transactional
    public List<WorkflowTriggerMatchView> claimDueSchedules() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<MatchRow> due = store.claimDueSchedules(now, 50);
        List<WorkflowTriggerMatchView> result = new ArrayList<>();
        for (MatchRow row : due) {
            Map<String, Object> config = readMap(row.config());
            OffsetDateTime scheduledAt = row.nextRunAt() == null ? now : row.nextRunAt();
            OffsetDateTime next = WorkflowSchedules.nextRun(config, now);
            store.updateTriggerNextRun(row.triggerId(), next, now);
            result.add(toMatchView(row, config, scheduledAt));
        }
        return result;
    }

    // ---------- 内部辅助 ----------

    private void replaceTriggers(UUID workflowId, UUID versionId, List<TriggerDef> defs,
                                 Map<String, TriggerRow> previous, OffsetDateTime now) {
        store.deleteTriggers(versionId);
        for (TriggerDef def : defs) {
            byte[] ciphertext = null;
            String masked = null;
            String fingerprint = null;
            if ("webhook".equals(def.type())) {
                if (def.secret() != null) {
                    ciphertext = cipher.encrypt(def.secret());
                    masked = CredentialCipher.mask(def.secret());
                    fingerprint = CredentialCipher.fingerprint(def.secret());
                } else {
                    TriggerRow old = previous.get(def.key());
                    if (old == null || old.secretCiphertext() == null) {
                        throw ForgeException.badRequest("WORKFLOW_WEBHOOK_SECRET_REQUIRED",
                                "webhook 触发器缺少密钥：" + def.key());
                    }
                    ciphertext = old.secretCiphertext();
                    masked = old.secretMasked();
                    fingerprint = old.secretFingerprint();
                }
            }
            store.insertTrigger(UUID.randomUUID(), TenantContextHolder.require().tenantId(), workflowId,
                    versionId, def.key(), def.type(), write(def.config()), ciphertext, masked, fingerprint,
                    null, now);
        }
    }

    private WorkflowView toView(WorkflowRow row) {
        VersionRow latest = store.latestVersion(row.id());
        VersionRow published = row.publishedVersionId() == null ? null
                : store.findVersionById(row.publishedVersionId());
        List<TriggerRow> triggerRows = published != null ? store.listTriggers(published.id())
                : latest != null ? store.listTriggers(latest.id()) : List.of();
        return new WorkflowView(
                row.id().toString(), row.key(), row.name(), row.description(), row.status(),
                latest == null ? null : latest.version(), latest == null ? null : latest.status(),
                published == null ? null : published.version(),
                published == null ? null : published.id().toString(),
                triggerRows.stream().map(this::toTriggerView).toList(),
                row.createdAt(), row.updatedAt());
    }

    /** 触发器密钥只允许存密文与掩码，版本 spec 中必须剥离 secret 字段。 */
    private Map<String, Object> sanitizeSpec(Map<String, Object> spec) {
        if (spec == null) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>(spec);
        if (spec.get("triggers") instanceof List<?> triggers) {
            List<Map<String, Object>> cleaned = new ArrayList<>();
            for (Object item : triggers) {
                if (item instanceof Map<?, ?> raw) {
                    Map<String, Object> trigger = new LinkedHashMap<>();
                    raw.forEach((key, value) -> {
                        if (!"secret".equals(String.valueOf(key))) {
                            trigger.put(String.valueOf(key), value);
                        }
                    });
                    cleaned.add(trigger);
                }
            }
            copy.put("triggers", cleaned);
        }
        return copy;
    }

    private WorkflowVersionView toVersionView(VersionRow row) {
        return new WorkflowVersionView(
                row.id().toString(), row.workflowId().toString(), row.version(), row.status(),
                sanitizeSpec(readMap(row.spec())), row.specDigest(), row.changelog(),
                row.createdBy() == null ? null : row.createdBy().toString(),
                row.createdAt(), row.publishedAt(), row.updatedAt(),
                store.listTriggers(row.id()).stream().map(this::toTriggerView).toList());
    }

    private WorkflowTriggerView toTriggerView(TriggerRow row) {
        return new WorkflowTriggerView(row.triggerKey(), row.type(), readMap(row.config()),
                row.secretMasked(), row.enabled(), row.nextRunAt(), row.lastRunAt());
    }

    private WorkflowTriggerMatchView toMatchView(MatchRow row, Map<String, Object> config,
                                                 OffsetDateTime scheduledAt) {
        return new WorkflowTriggerMatchView(
                row.workflowId().toString(), row.workflowKey(), row.workflowName(),
                row.versionId().toString(), row.version(), row.triggerKey(), row.triggerType(),
                config, row.specDigest(), readMap(row.spec()), scheduledAt);
    }

    private WorkflowRow requireWorkflow(UUID workflowId) {
        WorkflowRow row = store.findWorkflow(workflowId);
        if (row == null) {
            throw ForgeException.notFound("WORKFLOW_NOT_FOUND", "工作流不存在或不属于当前租户");
        }
        return row;
    }

    private VersionRow requireVersion(UUID workflowId, int version) {
        VersionRow row = store.findVersion(workflowId, version);
        if (row == null) {
            throw ForgeException.notFound("WORKFLOW_VERSION_NOT_FOUND", "工作流版本不存在");
        }
        return row;
    }

    private Map<String, TriggerRow> triggersByKey(List<TriggerRow> rows) {
        Map<String, TriggerRow> result = new LinkedHashMap<>();
        for (TriggerRow row : rows) {
            result.put(row.triggerKey(), row);
        }
        return result;
    }

    private Map<String, Boolean> secretFlags(Map<String, TriggerRow> rows) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        rows.forEach((key, row) -> result.put(key, row.secretCiphertext() != null));
        return result;
    }

    private TenantContext requireManage() {
        TenantContext context = TenantContextHolder.require();
        AgentRoles.requireManage(context);
        return context;
    }

    private UUID actor(TenantContext context) {
        return context.userId() == null ? new UUID(0L, 0L) : context.userId();
    }

    private ForgeException invalid(List<WorkflowIssue> errors) {
        List<ApiFieldError> fields = errors.stream()
                .map(error -> new ApiFieldError(error.path(), error.message())).toList();
        String detail = errors.isEmpty() ? "工作流定义不合法"
                : errors.get(0).path() + "：" + errors.get(0).message();
        return new ForgeException("WORKFLOW_SPEC_INVALID", HttpStatus.BAD_REQUEST,
                "工作流定义校验失败：" + detail, fields);
    }

    private String digest(Map<String, Object> spec) {
        return Hashes.sha256Hex(Hashes.canonicalJson(spec == null ? Map.of() : spec));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "工作流数据序列化失败", ex);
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
}
