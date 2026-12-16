package com.forge.api.app;

import com.forge.common.audit.Audited;
import com.forge.contracts.app.AppAccessPolicyView;
import com.forge.contracts.app.AppDeploymentView;
import com.forge.contracts.app.AppDetailView;
import com.forge.contracts.app.AppPreviewView;
import com.forge.contracts.app.AppRouteView;
import com.forge.contracts.app.AppTemplateView;
import com.forge.contracts.app.AppValidationView;
import com.forge.contracts.app.AppVersionView;
import com.forge.contracts.app.AppView;
import com.forge.contracts.app.CreateAppRequest;
import com.forge.contracts.app.CreateAppVersionRequest;
import com.forge.contracts.app.DeployAppRequest;
import com.forge.contracts.app.PromoteDeploymentRequest;
import com.forge.contracts.app.UpdateAppAccessPolicyRequest;
import com.forge.contracts.app.UpdateAppRequest;
import com.forge.contracts.app.UpdateAppVersionRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用平台接口。P3 用真实实现替换 P0 的 501 占位：
 * 模板、应用、版本、发布、预览、部署、回滚与访问策略。所有写操作写审计。
 */
@RestController
@RequestMapping("/api/v1")
public class AppController {

    private final AppService appService;
    private final AppDeploymentService deploymentService;
    private final AppAccessService accessService;

    public AppController(AppService appService, AppDeploymentService deploymentService,
                         AppAccessService accessService) {
        this.appService = appService;
        this.deploymentService = deploymentService;
        this.accessService = accessService;
    }

    @GetMapping("/app-templates")
    public List<AppTemplateView> templates() {
        return appService.templates();
    }

    @GetMapping("/apps")
    public List<AppView> listApps() {
        return appService.listApps();
    }

    @PostMapping("/apps")
    @Audited(action = "app.create", resourceType = "app")
    public ResponseEntity<AppDetailView> createApp(@Valid @RequestBody CreateAppRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(appService.createApp(request));
    }

    @GetMapping("/apps/{appId}")
    public AppDetailView getApp(@PathVariable UUID appId) {
        return appService.detail(appId);
    }

    @PatchMapping("/apps/{appId}")
    @Audited(action = "app.update", resourceType = "app")
    public AppDetailView updateApp(@PathVariable UUID appId,
                                   @Valid @RequestBody UpdateAppRequest request) {
        return appService.updateApp(appId, request);
    }

    @PostMapping("/apps/{appId}/versions")
    @Audited(action = "app.version.create", resourceType = "app")
    public ResponseEntity<AppVersionView> createVersion(@PathVariable UUID appId,
                                                         @Valid @RequestBody CreateAppVersionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(appService.createVersion(appId, request));
    }

    @PutMapping("/apps/{appId}/versions/{version}")
    @Audited(action = "app.version.update", resourceType = "app")
    public AppVersionView updateVersion(@PathVariable UUID appId, @PathVariable int version,
                                        @Valid @RequestBody UpdateAppVersionRequest request) {
        return appService.updateVersion(appId, version, request);
    }

    @PostMapping("/apps/{appId}/versions/{version}:validate")
    public AppValidationView validateVersion(@PathVariable UUID appId, @PathVariable int version) {
        return appService.validateVersion(appId, version);
    }

    @PostMapping("/apps/{appId}/versions/{version}:publish")
    @Audited(action = "app.version.publish", resourceType = "app")
    public AppVersionView publishVersion(@PathVariable UUID appId, @PathVariable int version) {
        return appService.publishVersion(appId, version);
    }

    @GetMapping("/apps/{appId}/versions/{version}/preview")
    public AppPreviewView preview(@PathVariable UUID appId, @PathVariable int version) {
        return appService.preview(appId, version);
    }

    @GetMapping("/apps/{appId}/deployments")
    public List<AppDeploymentView> listDeployments(@PathVariable UUID appId) {
        return deploymentService.listDeployments(appId);
    }

    @PostMapping("/apps/{appId}/deployments")
    @Audited(action = "app.deploy", resourceType = "app_deployment")
    public ResponseEntity<AppDeploymentView> deploy(@PathVariable UUID appId,
                                                    @Valid @RequestBody DeployAppRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(deploymentService.deploy(appId, request));
    }

    @GetMapping("/apps/{appId}/routes")
    public List<AppRouteView> routes(@PathVariable UUID appId) {
        return deploymentService.routes(appId);
    }

    @GetMapping("/apps/{appId}/access")
    public AppAccessPolicyView accessPolicy(@PathVariable UUID appId) {
        return deploymentService.accessPolicy(appId);
    }

    @PutMapping("/apps/{appId}/access")
    @Audited(action = "app.access.update", resourceType = "app")
    public AppAccessPolicyView updateAccess(@PathVariable UUID appId,
                                            @Valid @RequestBody UpdateAppAccessPolicyRequest request) {
        return deploymentService.updateAccessPolicy(appId, request);
    }

    @GetMapping("/apps/{appId}/access-check")
    public Map<String, Object> accessCheck(@PathVariable UUID appId) {
        AppAccessService.Decision decision = accessService.decide(appId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("allowed", decision.allowed());
        result.put("reason", decision.reason());
        result.put("visibility", decision.visibility());
        result.put("requiredRoles", decision.roles());
        return result;
    }

    @GetMapping("/deployments/{id}")
    public AppDeploymentView getDeployment(@PathVariable UUID id) {
        return deploymentService.getDeployment(id);
    }

    @PostMapping("/deployments/{id}:promote")
    @Audited(action = "app.deployment.promote", resourceType = "app_deployment")
    public AppDeploymentView promote(@PathVariable UUID id,
                                     @Valid @RequestBody PromoteDeploymentRequest request) {
        return deploymentService.promote(id, request.environment());
    }

    @PostMapping("/deployments/{id}:rollback")
    @Audited(action = "app.deployment.rollback", resourceType = "app_deployment")
    public AppDeploymentView rollback(@PathVariable UUID id) {
        return deploymentService.rollback(id);
    }
}
