package com.forge.api.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AppArtifactRendererTest {

    private final AppPlatformProperties properties = new AppPlatformProperties(
            true, "http://localhost:8081", "http://localhost:5173",
            new AppPlatformProperties.Local(".run/apps", 18100, 18199, "127.0.0.1", "python3", 10000, 3000),
            new AppPlatformProperties.K8s("apps.example.com", "nginx", "image:1", "forge-apps", 8080));
    private final AppArtifactRenderer renderer = new AppArtifactRenderer(properties, new ObjectMapper());

    @Test
    void rendersStandaloneHtmlWithoutScriptsAndEscapesUserContent() {
        Map<String, Object> document = Map.of(
                "apiVersion", "forge/v1",
                "kind", "App",
                "metadata", Map.of("key", "demo-app", "name", "Demo"),
                "spec", Map.of(
                        "pages", List.of(Map.of(
                                "key", "main",
                                "type", "chat",
                                "title", "<script>alert('x')</script>",
                                "config", Map.of(
                                        "welcome", "你好 <b>销售</b>",
                                        "suggestedQuestions", List.of("问题一"))),
                                Map.of(
                                        "key", "form",
                                        "type", "form",
                                        "title", "表单",
                                        "config", Map.of("fields", List.of(
                                                Map.of("key", "name", "label", "姓名", "type", "text"))))),
                        "permissions", Map.of("visibility", "tenant", "roles", List.of(),
                                "allowAnonymous", false),
                        "triggers", List.of(),
                        "resources", Map.of("cpu", "0.25", "memory", "256Mi"),
                        "environments", List.of("dev")));

        AppArtifactRenderer.Artifact artifact = renderer.render("demo-app", "Demo", "描述",
                2, document);

        assertThat(artifact.html()).doesNotContain("<script>alert");
        assertThat(artifact.html()).contains("&lt;script&gt;");
        assertThat(artifact.html()).contains("你好 &lt;b&gt;销售&lt;/b&gt;");
        assertThat(artifact.html()).contains("打开问答工作台");
        assertThat(artifact.html()).contains("触发器接口未接入");
        assertThat(artifact.html()).doesNotContain("onsubmit");
        assertThat(artifact.files())
                .containsKeys("index.html", "manifest.json", "health.json");
        String health = new String(artifact.files().get("health.json"), StandardCharsets.UTF_8);
        assertThat(health).contains("\"app\"").contains("demo-app").contains("\"status\"");
        assertThat(artifact.manifestJson()).contains("\"kind\" : \"AppBundle\"");
    }
}
