package com.forge.api.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.spi.app.AppDeploymentDriver;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class K8sAppDeploymentDriverTest {

    @TempDir
    Path tempDir;

    @Test
    void rendersManifestsAndNeverReportsActive() throws Exception {
        AppPlatformProperties properties = new AppPlatformProperties(
                true, "http://localhost:8081", "http://localhost:5173",
                new AppPlatformProperties.Local(tempDir.toString(), 18100, 18199,
                        "127.0.0.1", "python3", 10000, 3000),
                new AppPlatformProperties.K8s("apps.example.com", "nginx",
                        "registry/app-runtime:1", "forge-apps", 8080));
        K8sAppDeploymentDriver driver = new K8sAppDeploymentDriver(properties);

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("pages", List.of(Map.of("key", "main", "type", "chat", "title", "问答", "config", Map.of())));
        spec.put("permissions", Map.of("visibility", "tenant", "roles", List.of(),
                "allowAnonymous", false));
        spec.put("resources", Map.of("cpu", "0.5", "memory", "512Mi",
                "minReplicas", 2, "maxReplicas", 4));
        AppDeploymentDriver.DeployRequest request = new AppDeploymentDriver.DeployRequest(
                "11111111-2222-3333-4444-555555555555", "tenant-1", "demo", "demo-app", "演示应用",
                3, "prod", spec,
                Map.of("index.html", "<html>demo</html>".getBytes(StandardCharsets.UTF_8),
                        "manifest.json", "{}".getBytes(StandardCharsets.UTF_8),
                        "health.json", "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8)),
                Map.of());

        AppDeploymentDriver.DeployResult result = driver.deploy(request);

        assertThat(result.status()).isEqualTo("rendered");
        assertThat(result.unitRef()).startsWith("k8s://forge-apps-demo/");
        assertThat(result.accessUrl()).isEqualTo("https://demo-app-demo.apps.example.com");
        assertThat(result.health()).containsEntry("applied", false);
        assertThat(result.health()).containsEntry("healthy", false);
        assertThat(driver.health(new AppDeploymentDriver.UnitState(result.unitRef(), result.runtime()))
                .healthy()).isFalse();

        Path manifestDir = Path.of(String.valueOf(result.runtime().get("manifestDir")));
        assertThat(Files.exists(manifestDir.resolve("k8s/deployment.yaml"))).isTrue();
        assertThat(Files.exists(manifestDir.resolve("k8s/service.yaml"))).isTrue();
        assertThat(Files.exists(manifestDir.resolve("k8s/ingress.yaml"))).isTrue();
        assertThat(Files.exists(manifestDir.resolve("k8s/configmap.yaml"))).isTrue();
        assertThat(Files.exists(manifestDir.resolve("k8s/secret.yaml"))).isTrue();
        assertThat(Files.exists(manifestDir.resolve("k8s/hpa.yaml"))).isTrue();

        String all = Files.readString(manifestDir.resolve("k8s/all.yaml"));
        assertThat(all).contains("kind: Deployment")
                .contains("kind: Service")
                .contains("kind: Ingress")
                .contains("kind: ConfigMap")
                .contains("kind: Secret")
                .contains("kind: HorizontalPodAutoscaler")
                .contains("demo-app-demo.apps.example.com")
                .contains("replicas: 2")
                .contains("maxReplicas: 4");
        // 用 SnakeYAML 解析，确保缩进与多文档分隔合法。
        int documents = 0;
        for (Object ignored : new org.yaml.snakeyaml.Yaml().loadAll(all)) {
            documents++;
        }
        assertThat(documents).isEqualTo(6);
    }
}
