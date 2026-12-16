package com.forge.api.app;

import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 应用访问控制与运行时网关。本地驱动的进程只绑定 127.0.0.1，
 * 对外统一走 /apps/{tenantCode}/{appKey}：先校验租户与访问策略，再代取静态页面。
 */
@Service
public class AppAccessService {

    private final AppStore store;
    private final AppService appService;
    private final AppPlatformProperties properties;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public AppAccessService(AppStore store, AppService appService, AppPlatformProperties properties) {
        this.store = store;
        this.appService = appService;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public Decision decide(UUID appId) {
        TenantContext context = TenantContextHolder.require();
        AppRows.AppRow app = appService.requireApp(appId);
        AppRows.PolicyRow policy = store.findPolicy(appId);
        String visibility = policy == null ? "tenant" : policy.visibility();
        boolean allowAnonymous = policy != null && policy.allowAnonymous();
        List<String> roles = policy == null ? List.of() : List.of(policy.roles());

        if (allowAnonymous) {
            return new Decision(true, "anonymous_allowed", visibility, roles);
        }
        if (context.userId() == null) {
            return new Decision(false, "anonymous_denied", visibility, roles);
        }
        if (AppRoles.isAdmin(context)) {
            return new Decision(true, "tenant_admin", visibility, roles);
        }
        switch (visibility) {
            case "private" -> {
                if (app.ownerId().equals(context.userId())) {
                    return new Decision(true, "owner", visibility, roles);
                }
                return new Decision(false, "private_owner_only", visibility, roles);
            }
            case "roles" -> {
                boolean matched = roles.stream().anyMatch(context::hasRole);
                return new Decision(matched, matched ? "role_matched" : "role_denied", visibility, roles);
            }
            case "tenant" -> {
                return new Decision(true, "tenant_member", visibility, roles);
            }
            default -> {
                return new Decision(false, "unknown_visibility", visibility, roles);
            }
        }
    }

    @Transactional(readOnly = true)
    public RuntimePage load(String tenantCode, String appKey) {
        TenantContext context = TenantContextHolder.require();
        String currentTenantCode = store.findTenantCode(context.tenantId());
        if (currentTenantCode == null || !currentTenantCode.equals(tenantCode)) {
            throw ForgeException.notFound("APP_NOT_FOUND", "应用不存在");
        }
        AppRows.AppRow app = store.findAppByKey(appKey);
        if (app == null || !"active".equals(app.status())) {
            throw ForgeException.notFound("APP_NOT_FOUND", "应用不存在");
        }
        Decision decision = decide(app.id());
        if (!decision.allowed()) {
            throw ForgeException.forbidden("当前身份无权访问该应用：" + decision.reason());
        }
        AppRows.RouteRow route = activeRoute(app.id());
        if (route == null) {
            throw new ForgeException("APP_NOT_DEPLOYED", HttpStatus.SERVICE_UNAVAILABLE,
                    "应用没有已生效的部署");
        }
        AppRows.DeploymentRow deployment = store.findDeployment(route.deploymentId());
        if (deployment == null || !"active".equals(deployment.status())) {
            throw new ForgeException("APP_NOT_DEPLOYED", HttpStatus.SERVICE_UNAVAILABLE,
                    "应用部署未处于 active 状态");
        }
        if (!"local".equals(deployment.driver())) {
            throw new ForgeException("APP_RUNTIME_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                    "当前部署未下发到可访问的运行时（driver=" + deployment.driver() + "）");
        }
        Map<String, Object> runtime = store.parseObject(deployment.runtime());
        String host = String.valueOf(runtime.getOrDefault("host", properties.local().bindHost()));
        int port = runtime.get("port") instanceof Number number ? number.intValue() : 0;
        if (port <= 0) {
            throw new ForgeException("APP_RUNTIME_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE,
                    "部署单元缺少端口");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://" + host + ":" + port + "/index.html"))
                    .timeout(Duration.ofMillis(properties.local().healthTimeoutMs()))
                    .GET()
                    .build();
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new ForgeException("APP_RUNTIME_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                        "应用运行时返回 HTTP " + response.statusCode());
            }
            return new RuntimePage(response.body(), deployment.version(), deployment.id(),
                    deployment.environment());
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ForgeException("APP_RUNTIME_UNAVAILABLE", HttpStatus.BAD_GATEWAY,
                    "无法访问应用运行时：" + ex.getClass().getSimpleName());
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> deploymentHealth(String tenantCode, String appKey) {
        TenantContext context = TenantContextHolder.require();
        String currentTenantCode = store.findTenantCode(context.tenantId());
        if (currentTenantCode == null || !currentTenantCode.equals(tenantCode)) {
            throw ForgeException.notFound("APP_NOT_FOUND", "应用不存在");
        }
        AppRows.AppRow app = store.findAppByKey(appKey);
        if (app == null) {
            throw ForgeException.notFound("APP_NOT_FOUND", "应用不存在");
        }
        Decision decision = decide(app.id());
        if (!decision.allowed()) {
            throw ForgeException.forbidden("当前身份无权访问该应用：" + decision.reason());
        }
        AppRows.RouteRow route = activeRoute(app.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("app", app.key());
        if (route == null) {
            result.put("status", "not_deployed");
            result.put("healthy", false);
            return result;
        }
        AppRows.DeploymentRow deployment = store.findDeployment(route.deploymentId());
        result.put("status", deployment == null ? "not_deployed" : deployment.status());
        result.put("healthy", deployment != null && "active".equals(deployment.status()));
        result.put("version", deployment == null ? null : deployment.version());
        result.put("environment", deployment == null ? null : deployment.environment());
        result.put("accessUrl", route.accessUrl());
        return result;
    }

    private AppRows.RouteRow activeRoute(UUID appId) {
        return store.listRoutes(appId).stream()
                .filter(route -> "active".equals(route.status()))
                .sorted(Comparator.comparingInt(route -> priority(route.environment())))
                .findFirst().orElse(null);
    }

    private int priority(String environment) {
        return switch (environment) {
            case "prod" -> 0;
            case "staging" -> 1;
            default -> 2;
        };
    }

    public record Decision(boolean allowed, String reason, String visibility, List<String> roles) {
    }

    public record RuntimePage(byte[] body, int version, UUID deploymentId, String environment) {
    }
}
