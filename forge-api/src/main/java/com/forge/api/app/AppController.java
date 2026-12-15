package com.forge.api.app;

import com.forge.common.error.ForgeException;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用构建与部署扩展位（P0 仅冻结契约）：全部返回 501 FEATURE_NOT_ENABLED。
 * 页面 DSL、构建流水线与部署执行在 P1 实现，见 docs/architecture/07-app-platform.md。
 */
@RestController
@RequestMapping("/api/v1")
public class AppController {

    private static final String MESSAGE = "应用构建与部署将在 P1 提供";

    @GetMapping("/apps")
    public Map<String, Object> listApps() {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/apps")
    public Map<String, Object> createApp() {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @GetMapping("/apps/{appId}")
    public Map<String, Object> getApp(@PathVariable String appId) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/apps/{appId}/versions")
    public Map<String, Object> createVersion(@PathVariable String appId) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/apps/{appId}/versions/{version}:validate")
    public Map<String, Object> validateVersion(@PathVariable String appId, @PathVariable String version) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/apps/{appId}/versions/{version}:publish")
    public Map<String, Object> publishVersion(@PathVariable String appId, @PathVariable String version) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/apps/{appId}/deployments")
    public Map<String, Object> createDeployment(@PathVariable String appId) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/deployments/{id}:promote")
    public Map<String, Object> promote(@PathVariable String id) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @PostMapping("/deployments/{id}:rollback")
    public Map<String, Object> rollback(@PathVariable String id) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @GetMapping("/deployments/{id}")
    public Map<String, Object> getDeployment(@PathVariable String id) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }
}
