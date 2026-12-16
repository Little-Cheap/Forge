package com.forge.api.app;

import com.forge.common.error.ApiFieldError;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.util.Hashes;
import com.forge.contracts.app.AppAccessPolicyView;
import com.forge.contracts.app.AppDeploymentView;
import com.forge.contracts.app.AppDetailView;
import com.forge.contracts.app.AppPreviewView;
import com.forge.contracts.app.AppRouteView;
import com.forge.contracts.app.AppTemplateView;
import com.forge.contracts.app.AppTriggerView;
import com.forge.contracts.app.AppValidationView;
import com.forge.contracts.app.AppVersionView;
import com.forge.contracts.app.AppView;
import com.forge.contracts.app.CreateAppRequest;
import com.forge.contracts.app.CreateAppVersionRequest;
import com.forge.contracts.app.UpdateAppRequest;
import com.forge.contracts.app.UpdateAppVersionRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 应用定义、版本、发布与预览。所有写操作要求租户管理员或 Agent 开发者。 */
@Service
public class AppService {

    private static final int MAX_SPEC_BYTES = 256 * 1024;
    private static final UUID SYSTEM_ACTOR = new UUID(0L, 0L);

    private final AppStore store;
    private final AppTemplates templates;
    private final AppSpecValidator validator;
    private final AppArtifactRenderer renderer;
    private final ObjectMapper json;

    public AppService(AppStore store, AppTemplates templates, AppSpecValidator validator,
                      AppArtifactRenderer renderer, ObjectMapper json) {
        this.store = store;
        this.templates = templates;
        this.validator = validator;
        this.renderer = renderer;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<AppTemplateView> templates() {
        return templates.list();
    }

    @Transactional(readOnly = true)
    public List<AppView> listApps() {
        return store.listApps().stream().map(this::toView).toList();
    }

    @Transactional
    public AppDetailView createApp(CreateAppRequest request) {
        TenantContext context = requireManage();
        if (store.findAppByKey(request.key()) != null) {
            throw ForgeException.badRequest("APP_KEY_EXISTS", "应用 key 已存在：" + request.key());
        }
        AppTemplateView template = templates.require(request.templateKey());
        Map<String, Object> document = templates.build(template, request);
        AppValidationView validation = validator.validate(document);
        rejectErrors(validation);

        UUID appId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String key = request.key();
        String name = request.name();
        String description = request.description();

        store.insertApp(appId, context.tenantId(), key, name, description, template.key(),
                context.userId() == null ? SYSTEM_ACTOR : context.userId(), now);
        store.insertVersion(versionId, appId, context.tenantId(), 1, write(document),
                request.changelog() == null ? "由模板 " + template.key() + " 创建" : request.changelog(),
                context.userId() == null ? SYSTEM_ACTOR : context.userId(), now);
        replaceTriggers(appId, versionId, validator.triggersOf(document));

        Map<String, Object> permissions = AppSpecValidator.asMap(specOf(document).get("permissions"));
        store.upsertPolicy(UUID.randomUUID(), context.tenantId(), appId,
                String.valueOf(permissions.getOrDefault("visibility", "tenant")),
                rolesOf(permissions), Boolean.TRUE.equals(permissions.get("allowAnonymous")),
                context.userId(), now);
        return detail(appId);
    }

    @Transactional(readOnly = true)
    public AppDetailView detail(UUID appId) {
        AppRows.AppRow app = requireApp(appId);
        List<AppVersionView> versions = store.listVersions(appId).stream()
                .map(row -> toVersion(row, store.listTriggers(row.id()))).toList();
        List<AppDeploymentView> deployments = store.listDeployments(appId).stream()
                .map(this::toDeployment).toList();
        List<AppRouteView> routes = store.listRoutes(appId).stream().map(this::toRoute).toList();
        List<AppTriggerView> triggers = store.listLatestTriggers(appId).stream().map(this::toTrigger).toList();
        AppRows.PolicyRow policy = store.findPolicy(appId);
        AppAccessPolicyView policyView = policy == null
                ? new AppAccessPolicyView(appId, "tenant", List.of(), false, null, null)
                : new AppAccessPolicyView(appId, policy.visibility(), List.of(policy.roles()),
                policy.allowAnonymous(), policy.updatedBy(), policy.updatedAt());
        return new AppDetailView(toView(app), versions, deployments, routes, triggers, policyView);
    }

    @Transactional
    public AppDetailView updateApp(UUID appId, UpdateAppRequest request) {
        requireManage();
        requireApp(appId);
        store.updateApp(appId, request.name(), request.description(), request.status(),
                OffsetDateTime.now(ZoneOffset.UTC));
        return detail(appId);
    }

    @Transactional
    public AppVersionView createVersion(UUID appId, CreateAppVersionRequest request) {
        TenantContext context = requireManage();
        requireApp(appId);
        Map<String, Object> document;
        if (request.spec() == null) {
            AppRows.VersionRow latest = store.latestVersion(appId);
            if (latest == null) {
                throw ForgeException.badRequest("APP_VERSION_EMPTY", "应用没有可克隆的版本");
            }
            document = read(latest.spec());
        } else {
            document = request.spec();
            ensureSize(document);
        }
        List<AppTriggerView> triggers = request.triggers() == null
                ? validator.triggersOf(document) : request.triggers();
        int nextVersion = nextVersion(appId);
        UUID versionId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID actor = context.userId() == null
                ? UUID.fromString("00000000-0000-0000-0000-000000000000") : context.userId();
        store.insertVersion(versionId, appId, context.tenantId(), nextVersion, write(document),
                request.changelog(), actor, now);
        replaceTriggers(appId, versionId, triggers);
        return toVersion(store.findVersionById(versionId), store.listTriggers(versionId));
    }

    @Transactional
    public AppVersionView updateVersion(UUID appId, int version, UpdateAppVersionRequest request) {
        requireManage();
        requireApp(appId);
        ensureSize(request.spec());
        int updated = store.updateDraftSpec(appId, version, write(request.spec()), request.changelog());
        if (updated == 0) {
            AppRows.VersionRow existing = store.findVersion(appId, version);
            if (existing == null) {
                throw ForgeException.notFound("APP_VERSION_NOT_FOUND", "版本不存在：" + version);
            }
            throw new ForgeException("APP_VERSION_IMMUTABLE", HttpStatus.CONFLICT,
                    "只有 draft 版本可以修改，当前状态：" + existing.status());
        }
        AppRows.VersionRow row = store.findVersion(appId, version);
        List<AppTriggerView> triggers = request.triggers() == null
                ? validator.triggersOf(request.spec()) : request.triggers();
        replaceTriggers(appId, row.id(), triggers);
        return toVersion(row, store.listTriggers(row.id()));
    }

    @Transactional(readOnly = true)
    public AppValidationView validateVersion(UUID appId, int version) {
        requireApp(appId);
        AppRows.VersionRow row = requireVersion(appId, version);
        return validator.validate(read(row.spec()));
    }

    @Transactional
    public AppVersionView publishVersion(UUID appId, int version) {
        requireManage();
        requireApp(appId);
        AppRows.VersionRow row = requireVersion(appId, version);
        if (!"draft".equals(row.status())) {
            throw new ForgeException("APP_VERSION_IMMUTABLE", HttpStatus.CONFLICT,
                    "只有 draft 版本可以发布，当前状态：" + row.status());
        }
        Map<String, Object> document = read(row.spec());
        AppValidationView validation = validator.validate(document);
        rejectErrors(validation);
        String digest = Hashes.sha256Hex(Hashes.canonicalJson(document));
        int updated = store.publishVersion(row.id(), digest);
        if (updated == 0) {
            throw new ForgeException("APP_VERSION_IMMUTABLE", HttpStatus.CONFLICT,
                    "版本状态已变化，请刷新后重试");
        }
        store.deprecateOtherPublished(appId, row.id());
        replaceTriggers(appId, row.id(), validator.triggersOf(document));
        return toVersion(store.findVersionById(row.id()), store.listTriggers(row.id()));
    }

    @Transactional(readOnly = true)
    public AppPreviewView preview(UUID appId, int version) {
        AppRows.AppRow app = requireApp(appId);
        AppRows.VersionRow row = requireVersion(appId, version);
        Map<String, Object> document = read(row.spec());
        AppValidationView validation = validator.validate(document);
        AppArtifactRenderer.Artifact artifact = renderer.render(app.key(), app.name(), app.description(),
                row.version(), document);
        List<AppValidationView.Issue> warnings = validation.issues().stream()
                .filter(issue -> "warning".equals(issue.level())).toList();
        return new AppPreviewView(app.key(), app.name(), row.version(), row.status(), document,
                artifact.html(), warnings);
    }

    AppRows.AppRow requireApp(UUID appId) {
        AppRows.AppRow app = store.findApp(appId);
        if (app == null) {
            throw ForgeException.notFound("APP_NOT_FOUND", "应用不存在或不属于当前租户");
        }
        return app;
    }

    AppRows.VersionRow requireVersion(UUID appId, int version) {
        AppRows.VersionRow row = store.findVersion(appId, version);
        if (row == null) {
            throw ForgeException.notFound("APP_VERSION_NOT_FOUND", "版本不存在：" + version);
        }
        return row;
    }

    Map<String, Object> read(String spec) {
        try {
            return json.readValue(spec, new com.fasterxml.jackson.core.type.TypeReference<>() {
            });
        } catch (Exception ex) {
            throw ForgeException.internal("APP_SPEC_CORRUPTED", "应用定义损坏，无法解析", ex);
        }
    }

    String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception ex) {
            throw ForgeException.internal("APP_SPEC_SERIALIZE_FAILED", "应用定义无法序列化", ex);
        }
    }

    private Map<String, Object> specOf(Map<String, Object> document) {
        return AppSpecValidator.asMap(document.get("spec"));
    }

    private void ensureSize(Map<String, Object> document) {
        if (write(document).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_SPEC_BYTES) {
            throw ForgeException.badRequest("APP_SPEC_TOO_LARGE", "应用定义不能超过 256 KB");
        }
    }

    private void replaceTriggers(UUID appId, UUID versionId, List<AppTriggerView> triggers) {
        AppRows.AppRow app = store.findApp(appId);
        store.deleteTriggers(versionId);
        for (AppTriggerView trigger : triggers) {
            store.insertTrigger(UUID.randomUUID(), appId, versionId, app.tenantId(), trigger.type(),
                    trigger.key(), write(trigger.configOrEmpty()), trigger.enabledOrDefault());
        }
    }

    private void rejectErrors(AppValidationView validation) {
        List<AppValidationView.Issue> errors = validation.issues().stream()
                .filter(issue -> "error".equals(issue.level())).toList();
        if (errors.isEmpty()) {
            return;
        }
        List<ApiFieldError> fields = errors.stream()
                .map(issue -> new ApiFieldError(issue.field(), issue.message())).toList();
        throw new ForgeException("APP_SPEC_INVALID", HttpStatus.BAD_REQUEST,
                "应用定义校验失败：" + errors.get(0).message(), fields);
    }

    private TenantContext requireManage() {
        TenantContext context = TenantContextHolder.require();
        AppRoles.requireManage(context);
        return context;
    }

    private int nextVersion(UUID appId) {
        AppRows.VersionRow latest = store.latestVersion(appId);
        return latest == null ? 1 : latest.version() + 1;
    }

    private AppView toView(AppRows.AppRow row) {
        return new AppView(row.id(), row.key(), row.name(), row.description(), row.templateKey(),
                row.status(), row.ownerId(), row.latestVersion(), row.latestVersionStatus(),
                row.deploymentCount(), row.createdAt(), row.updatedAt());
    }

    private AppVersionView toVersion(AppRows.VersionRow row, List<AppRows.TriggerRow> triggers) {
        return new AppVersionView(row.id(), row.appId(), row.version(), row.status(), row.schemaVersion(),
                read(row.spec()), row.bundleDigest(), row.changelog(), row.createdBy(), row.createdAt(),
                row.publishedAt(), triggers.stream().map(this::toTrigger).toList());
    }

    private AppTriggerView toTrigger(AppRows.TriggerRow row) {
        return new AppTriggerView(row.type(), row.key(), store.parseObject(row.config()), row.enabled());
    }

    private AppDeploymentView toDeployment(AppRows.DeploymentRow row) {
        return new AppDeploymentView(row.id(), row.appId(), row.appVersionId(), row.version(),
                row.environment(), row.driver(), row.status(), row.unitRef(), row.accessUrl(),
                store.parseObject(row.health()), store.parseObject(row.runtime()), row.failureReason(),
                row.previousId(), row.createdAt(), row.updatedAt());
    }

    private AppRouteView toRoute(AppRows.RouteRow row) {
        return new AppRouteView(row.id(), row.appId(), row.deploymentId(), row.environment(),
                row.path(), row.accessUrl(), row.status(), row.updatedAt());
    }

    private static String[] rolesOf(Map<String, Object> permissions) {
        List<Object> roles = AppSpecValidator.asList(permissions.get("roles"));
        List<String> result = new ArrayList<>();
        for (Object role : roles) {
            if (role != null && !String.valueOf(role).isBlank()) {
                result.add(String.valueOf(role).trim());
            }
        }
        return result.toArray(String[]::new);
    }

    // 供部署服务复用视图转换
    AppDeploymentView deploymentView(AppRows.DeploymentRow row) {
        return toDeployment(row);
    }
}
