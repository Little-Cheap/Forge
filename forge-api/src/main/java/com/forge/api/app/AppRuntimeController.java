package com.forge.api.app;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应用对外访问入口。所有请求先经过租户与访问策略校验，再由网关代取本地运行时页面，
 * 因此本地进程可以只绑定 127.0.0.1。生产环境由 Ingress + 平台网关注入同样的策略。
 */
@RestController
public class AppRuntimeController {

    private final AppAccessService accessService;

    public AppRuntimeController(AppAccessService accessService) {
        this.accessService = accessService;
    }

    @GetMapping("/apps/{tenantCode}/{appKey}")
    public ResponseEntity<byte[]> page(@PathVariable String tenantCode, @PathVariable String appKey) {
        AppAccessService.RuntimePage page = accessService.load(tenantCode, appKey);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Content-Security-Policy",
                        "default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'")
                .header("X-Forge-App-Version", String.valueOf(page.version()))
                .header("X-Forge-Deployment", page.deploymentId().toString())
                .header("X-Forge-App-Environment", page.environment())
                .body(page.body());
    }

    @GetMapping("/apps/{tenantCode}/{appKey}/health")
    public Map<String, Object> health(@PathVariable String tenantCode, @PathVariable String appKey) {
        return accessService.deploymentHealth(tenantCode, appKey);
    }
}
