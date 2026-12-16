package com.forge.api.app;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.app.AppAccessPolicyView;
import com.forge.contracts.app.AppDeploymentView;
import com.forge.contracts.app.AppRouteView;
import com.forge.contracts.app.DeployAppRequest;
import com.forge.contracts.app.UpdateAppAccessPolicyRequest;
import com.forge.spi.app.AppDeploymentDriver;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 一键部署、健康检查、失败回退与回滚。
 *
 * <p>部署顺序：写 deploying 记录 → 驱动生成产物并启动 → 健康检查 → 通过后才切路由；
 * 未通过则记录 failed 与原因，并确认上一部署仍可用（必要时重启上一单元），不伪造 active。
 */
@Service
public class AppDeploymentService {

    private final AppStore store;
    private final AppService appService;
    private final AppArtifactRenderer renderer;
    private final List<AppDeploymentDriver> drivers;

    public AppDeploymentService(AppStore store, AppService appService,
                                AppArtifactRenderer renderer, List<AppDeploymentDriver> drivers) {
        this.store = store;
        this.appService = appService;
        this.renderer = renderer;
        this.drivers = drivers;
    }

    @Transactional
    public AppDeploymentView deploy(UUID appId, DeployAppRequest request) {
        TenantContext context = requireManage();
        AppRows.AppRow app = appService.requireApp(appId);
        AppRows.VersionRow version = resolveVersion(appId, request.version());
        AppDeploymentDriver driver = selectDriver(request.environment());

        AppRows.DeploymentRow previous = store.findActiveDeployment(appId, request.environment());
        UUID deploymentId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        store.insertDeployment(deploymentId, appId, version.id(), context.tenantId(),
                request.environment(), driver.name(), "deploying",
                previous == null ? null : previous.id(), now);

        Map<String, Object> document = appService.read(version.spec());
        AppArtifactRenderer.Artifact artifact = renderer.render(app.key(), app.name(), app.description(),
                version.version(), document);
        AppDeploymentDriver.DeployRequest deployRequest = new AppDeploymentDriver.DeployRequest(
                deploymentId.toString(),
                context.tenantId().toString(),
                tenantCode(context.tenantId()),
                app.key(),
                app.name(),
                version.version(),
                request.environment(),
                AppSpecValidator.asMap(document.get("spec")),
                artifact.files(),
                Map.of());

        AppDeploymentDriver.DeployResult result;
        try {
            result = driver.deploy(deployRequest);
        } catch (RuntimeException ex) {
            result = AppDeploymentDriver.DeployResult.failed(null,
                    "部署驱动异常：" + ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                    Map.of("healthy", false), Map.of());
        }

        Map<String, Object> health = new LinkedHashMap<>(
                result.health() == null ? Map.of() : result.health());
        Map<String, Object> runtime = new LinkedHashMap<>(
                result.runtime() == null ? Map.of() : result.runtime());
        health.put("driver", driver.name());
        health.put("environment", request.environment());
        health.put("checkedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());

        String status = result.status() == null ? "failed" : result.status();
        if ("active".equals(status)) {
            store.finishDeployment(deploymentId, "active", result.unitRef(), result.accessUrl(),
                    appService.write(health), appService.write(runtime), null,
                    OffsetDateTime.now(ZoneOffset.UTC));
            switchRoute(context.tenantId(), appId, deploymentId, request.environment(),
                    result.accessUrl(), OffsetDateTime.now(ZoneOffset.UTC));
            store.markOtherActiveSuperseded(appId, request.environment(), deploymentId,
                    OffsetDateTime.now(ZoneOffset.UTC));
        } else if ("rendered".equals(status)) {
            // 仅生成清单：保留 planned URL，但不切路由、不标记 active。
            store.finishDeployment(deploymentId, "rendered", result.unitRef(), result.accessUrl(),
                    appService.write(health), appService.write(runtime), null,
                    OffsetDateTime.now(ZoneOffset.UTC));
        } else {
            Map<String, Object> rollback = restorePrevious(previous);
            health.put("rollback", rollback);
            store.finishDeployment(deploymentId, "failed", result.unitRef(), null,
                    appService.write(health), appService.write(runtime),
                    result.failureReason() == null ? "部署失败，驱动未返回原因" : result.failureReason(),
                    OffsetDateTime.now(ZoneOffset.UTC));
        }
        return appService.deploymentView(store.findDeployment(deploymentId));
    }

    @Transactional
    public AppDeploymentView promote(UUID deploymentId, String environment) {
        requireManage();
        AppRows.DeploymentRow deployment = requireDeployment(deploymentId);
        AppRows.VersionRow version = store.findVersionById(deployment.appVersionId());
        if (version == null) {
            throw ForgeException.notFound("APP_VERSION_NOT_FOUND", "部署关联的版本不存在");
        }
        return deploy(deployment.appId(), new DeployAppRequest(environment, version.version()));
    }

    @Transactional
    public AppDeploymentView rollback(UUID deploymentId) {
        TenantContext context = requireManage();
        AppRows.DeploymentRow deployment = requireDeployment(deploymentId);
        if (deployment.previousId() == null) {
            throw new ForgeException("APP_ROLLBACK_UNAVAILABLE", HttpStatus.CONFLICT,
                    "该部署没有上一版本，无法回滚");
        }
        AppRows.DeploymentRow previous = store.findDeployment(deployment.previousId());
        if (previous == null) {
            throw new ForgeException("APP_ROLLBACK_UNAVAILABLE", HttpStatus.CONFLICT,
                    "上一版本部署记录不存在");
        }
        AppDeploymentDriver driver = driverByName(previous.driver());
        AppDeploymentDriver.DeployResult result = driver.rollback(new AppDeploymentDriver.UnitState(
                previous.unitRef(), store.parseObject(previous.runtime())));
        Map<String, Object> health = new LinkedHashMap<>(
                result.health() == null ? Map.of() : result.health());
        if (!"active".equals(result.status())) {
            throw new ForgeException("APP_ROLLBACK_FAILED", HttpStatus.CONFLICT,
                    "回滚失败：" + result.failureReason());
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Map<String, Object> runtime = new LinkedHashMap<>(
                result.runtime() == null ? Map.of() : result.runtime());
        store.updateDeploymentHealth(previous.id(), "active", appService.write(health),
                appService.write(runtime), now);
        String accessUrl = result.accessUrl() == null ? previous.accessUrl() : result.accessUrl();
        switchRoute(context.tenantId(), deployment.appId(), previous.id(), previous.environment(),
                accessUrl, now);

        Map<String, Object> currentHealth = new LinkedHashMap<>(store.parseObject(deployment.health()));
        Map<String, Object> rollbackInfo = new LinkedHashMap<>();
        rollbackInfo.put("toDeploymentId", previous.id());
        rollbackInfo.put("toVersion", previous.version());
        rollbackInfo.put("at", now.toString());
        rollbackInfo.put("result", "active");
        currentHealth.put("rollback", rollbackInfo);
        store.updateDeploymentHealth(deployment.id(), "rolled_back", appService.write(currentHealth),
                appService.write(store.parseObject(deployment.runtime())), now);
        return appService.deploymentView(store.findDeployment(deployment.id()));
    }

    @Transactional(readOnly = true)
    public AppDeploymentView getDeployment(UUID deploymentId) {
        return appService.deploymentView(requireDeployment(deploymentId));
    }

    @Transactional(readOnly = true)
    public List<AppDeploymentView> listDeployments(UUID appId) {
        appService.requireApp(appId);
        return store.listDeployments(appId).stream().map(appService::deploymentView).toList();
    }

    @Transactional(readOnly = true)
    public List<AppRouteView> routes(UUID appId) {
        appService.requireApp(appId);
        return store.listRoutes(appId).stream()
                .map(row -> new AppRouteView(row.id(), row.appId(), row.deploymentId(), row.environment(),
                        row.path(), row.accessUrl(), row.status(), row.updatedAt()))
                .toList();
    }

    @Transactional
    public AppAccessPolicyView updateAccessPolicy(UUID appId, UpdateAppAccessPolicyRequest request) {
        TenantContext context = requireManage();
        appService.requireApp(appId);
        List<String> roles = request.roles().stream()
                .map(role -> role == null ? "" : role.trim())
                .filter(role -> !role.isEmpty())
                .distinct()
                .toList();
        if ("roles".equals(request.visibility()) && roles.isEmpty()) {
            throw ForgeException.badRequest("APP_ROLES_REQUIRED",
                    "可见范围为 roles 时至少需要一个角色");
        }
        if ("private".equals(request.visibility()) && Boolean.TRUE.equals(request.allowAnonymous())) {
            throw ForgeException.badRequest("APP_ANONYMOUS_CONFLICT",
                    "private 应用不允许匿名访问");
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        store.upsertPolicy(UUID.randomUUID(), context.tenantId(), appId, request.visibility(),
                roles.toArray(String[]::new), Boolean.TRUE.equals(request.allowAnonymous()),
                context.userId(), now);
        return accessPolicy(appId);
    }

    @Transactional(readOnly = true)
    public AppAccessPolicyView accessPolicy(UUID appId) {
        appService.requireApp(appId);
        AppRows.PolicyRow policy = store.findPolicy(appId);
        if (policy == null) {
            return new AppAccessPolicyView(appId, "tenant", List.of(), false, null, null);
        }
        return new AppAccessPolicyView(appId, policy.visibility(), List.of(policy.roles()),
                policy.allowAnonymous(), policy.updatedBy(), policy.updatedAt());
    }

    AppRows.DeploymentRow requireDeployment(UUID deploymentId) {
        AppRows.DeploymentRow row = store.findDeployment(deploymentId);
        if (row == null) {
            throw ForgeException.notFound("APP_DEPLOYMENT_NOT_FOUND", "部署记录不存在或不属于当前租户");
        }
        return row;
    }

    AppDeploymentDriver driverByName(String name) {
        return drivers.stream()
                .filter(driver -> driver.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new ForgeException("APP_DRIVER_NOT_AVAILABLE",
                        HttpStatus.SERVICE_UNAVAILABLE, "部署驱动不可用：" + name));
    }

    private AppRows.VersionRow resolveVersion(UUID appId, Integer version) {
        if (version == null) {
            AppRows.VersionRow latest = store.latestPublished(appId);
            if (latest == null) {
                throw ForgeException.badRequest("APP_VERSION_NOT_PUBLISHED", "应用还没有已发布版本");
            }
            return latest;
        }
        AppRows.VersionRow row = appService.requireVersion(appId, version);
        if (!"published".equals(row.status())) {
            throw new ForgeException("APP_VERSION_NOT_PUBLISHED", HttpStatus.CONFLICT,
                    "只能部署已发布版本，当前状态：" + row.status());
        }
        return row;
    }

    private AppDeploymentDriver selectDriver(String environment) {
        return drivers.stream()
                .filter(driver -> driver.supports(environment))
                .findFirst()
                .orElseThrow(() -> new ForgeException("APP_DRIVER_NOT_AVAILABLE",
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "环境 " + environment + " 没有可用部署驱动"));
    }

    private void switchRoute(UUID tenantId, UUID appId, UUID deploymentId, String environment,
                             String accessUrl, OffsetDateTime now) {
        String tenantCode = tenantCode(tenantId);
        if (tenantCode == null) {
            throw ForgeException.internal("APP_TENANT_MISSING", "当前租户不存在，无法写入访问路由",
                    new IllegalStateException("tenant missing"));
        }
        String path = "/apps/" + tenantCode + "/" + store.findApp(appId).key();
        store.upsertRoute(UUID.randomUUID(), tenantId, appId, deploymentId, environment, path,
                accessUrl == null ? path : accessUrl, now);
    }

    private Map<String, Object> restorePrevious(AppRows.DeploymentRow previous) {
        Map<String, Object> info = new LinkedHashMap<>();
        if (previous == null) {
            info.put("restored", false);
            info.put("reason", "没有上一版本可回退");
            return info;
        }
        info.put("previousDeploymentId", previous.id());
        info.put("previousVersion", previous.version());
        try {
            AppDeploymentDriver driver = driverByName(previous.driver());
            AppDeploymentDriver.UnitState state = new AppDeploymentDriver.UnitState(
                    previous.unitRef(), store.parseObject(previous.runtime()));
            AppDeploymentDriver.HealthResult health = driver.health(state);
            if (health.healthy()) {
                info.put("restored", true);
                info.put("action", "previous_still_healthy");
                return info;
            }
            AppDeploymentDriver.DeployResult result = driver.rollback(state);
            boolean restored = "active".equals(result.status());
            info.put("restored", restored);
            info.put("action", "restart_previous");
            if (result.failureReason() != null) {
                info.put("message", result.failureReason());
            }
            if (restored) {
                store.updateDeploymentHealth(previous.id(), "active",
                        appService.write(result.health() == null ? Map.of() : result.health()),
                        appService.write(result.runtime() == null ? Map.of() : result.runtime()),
                        OffsetDateTime.now(ZoneOffset.UTC));
            }
        } catch (RuntimeException ex) {
            info.put("restored", false);
            info.put("action", "previous_restore_failed");
            info.put("message", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        return info;
    }

    private String tenantCode(UUID tenantId) {
        return store.findTenantCode(tenantId);
    }

    private TenantContext requireManage() {
        TenantContext context = TenantContextHolder.require();
        AppRoles.requireManage(context);
        return context;
    }
}
