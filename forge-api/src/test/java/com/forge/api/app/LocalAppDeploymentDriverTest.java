package com.forge.api.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.spi.app.AppDeploymentDriver;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalAppDeploymentDriverTest {

    @TempDir
    Path tempDir;

    @Test
    void reportsFailedInsteadOfFakeSuccessWhenProcessCannotStart() {
        AppPlatformProperties properties = new AppPlatformProperties(
                true, "http://localhost:8081", "http://localhost:5173",
                new AppPlatformProperties.Local(tempDir.toString(), 18200, 18210,
                        "127.0.0.1", "definitely-not-a-python-binary", 1000, 1000),
                new AppPlatformProperties.K8s("apps.example.com", "nginx", "image:1", "forge-apps", 8080));
        LocalAppDeploymentDriver driver = new LocalAppDeploymentDriver(properties);
        AppDeploymentDriver.DeployRequest request = new AppDeploymentDriver.DeployRequest(
                "11111111-2222-3333-4444-555555555555", "tenant-1", "demo", "demo-app", "演示应用",
                1, "dev", Map.of(),
                Map.of("index.html", "<html>demo</html>".getBytes(StandardCharsets.UTF_8),
                        "health.json", "{\"status\":\"ok\",\"app\":\"demo-app\"}"
                                .getBytes(StandardCharsets.UTF_8)),
                Map.of());

        AppDeploymentDriver.DeployResult result = driver.deploy(request);

        assertThat(result.status()).isEqualTo("failed");
        assertThat(result.failureReason()).contains("启动本地进程失败");
        assertThat(result.accessUrl()).isNull();
        assertThat(result.health()).containsEntry("healthy", false);
    }
}
