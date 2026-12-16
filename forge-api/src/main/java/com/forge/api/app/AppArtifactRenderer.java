package com.forge.api.app;

import com.forge.contracts.app.AppTriggerView;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 应用产物渲染器：把 forge/v1 定义渲染成无脚本、可审计的静态入口页。
 * 不生成任意 JavaScript；页面只展示平台已有能力（问答/工单）的入口，不伪造业务结果。
 */
@Component
public class AppArtifactRenderer {

    private final AppPlatformProperties properties;
    private final ObjectMapper json;

    public AppArtifactRenderer(AppPlatformProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public Artifact render(String appKey, String appName, String description, int version,
                           Map<String, Object> document) {
        Map<String, Object> spec = AppSpecValidator.asMap(document.get("spec"));
        List<Object> pages = AppSpecValidator.asList(spec.get("pages"));
        String html = renderHtml(appKey, appName, description, version, spec, pages);
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("status", "ok");
        health.put("app", appKey);
        health.put("version", version);
        String healthJson = writeJson(health);

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("apiVersion", "forge/v1");
        manifest.put("kind", "AppBundle");
        manifest.put("appKey", appKey);
        manifest.put("appName", appName);
        manifest.put("version", version);
        manifest.put("generatedAt", OffsetDateTime.now(ZoneOffset.UTC).toString());
        manifest.put("pages", pages);
        manifest.put("permissions", AppSpecValidator.asMap(spec.get("permissions")));
        manifest.put("triggers", AppSpecValidator.asList(spec.get("triggers")));
        manifest.put("resources", AppSpecValidator.asMap(spec.get("resources")));
        manifest.put("capabilities", Map.of(
                "agentRef", String.valueOf(spec.getOrDefault("agentRef", "")),
                "knowledgeBaseRef", String.valueOf(spec.getOrDefault("knowledgeBaseRef", ""))));
        String manifestJson = writeJson(manifest);

        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("index.html", html.getBytes(StandardCharsets.UTF_8));
        files.put("health.json", healthJson.getBytes(StandardCharsets.UTF_8));
        files.put("manifest.json", manifestJson.getBytes(StandardCharsets.UTF_8));
        return new Artifact(html, manifestJson, files);
    }

    private String renderHtml(String appKey, String appName, String description, int version,
                              Map<String, Object> spec, List<Object> pages) {
        StringBuilder html = new StringBuilder(4096);
        html.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<meta name=\"forge-app\" content=\"").append(escape(appKey)).append("\">")
                .append("<title>").append(escape(appName)).append("</title><style>")
                .append(css()).append("</style></head><body>")
                .append("<header class=\"hero\"><span class=\"badge\">Forge App · v").append(version)
                .append("</span><h1>").append(escape(appName)).append("</h1>");
        if (description != null && !description.isBlank()) {
            html.append("<p class=\"desc\">").append(escape(description)).append("</p>");
        }
        html.append("<div class=\"meta\"><span>key: ").append(escape(appKey)).append("</span>");
        String agentRef = AppSpecValidator.asString(spec.get("agentRef"));
        if (agentRef != null && !agentRef.isBlank()) {
            html.append("<span>Agent: ").append(escape(agentRef)).append("</span>");
        }
        String kbRef = AppSpecValidator.asString(spec.get("knowledgeBaseRef"));
        if (kbRef != null && !kbRef.isBlank()) {
            html.append("<span>知识库: ").append(escape(kbRef)).append("</span>");
        }
        html.append("</div></header>");

        if (pages.size() > 1) {
            html.append("<nav class=\"tabs\">");
            for (Object item : pages) {
                Map<String, Object> page = AppSpecValidator.asMap(item);
                String pageKey = String.valueOf(page.getOrDefault("key", "page"));
                html.append("<a href=\"#page-").append(escape(pageKey)).append("\">")
                        .append(escape(String.valueOf(page.getOrDefault("title", pageKey)))).append("</a>");
            }
            html.append("</nav>");
        }

        html.append("<main>");
        for (Object item : pages) {
            Map<String, Object> page = AppSpecValidator.asMap(item);
            String type = String.valueOf(page.getOrDefault("type", "chat"));
            String pageKey = String.valueOf(page.getOrDefault("key", "page"));
            html.append("<section class=\"panel\" id=\"page-").append(escape(pageKey)).append("\">")
                    .append("<h2>").append(escape(String.valueOf(page.getOrDefault("title", appName))))
                    .append("</h2>");
            switch (type) {
                case "chat" -> renderChat(html, AppSpecValidator.asMap(page.get("config")));
                case "form" -> renderForm(html, AppSpecValidator.asMap(page.get("config")));
                case "ticket" -> renderTicket(html, AppSpecValidator.asMap(page.get("config")));
                default -> html.append("<p class=\"hint\">未知页面类型，未渲染。</p>");
            }
            html.append("</section>");
        }
        html.append("</main>");

        List<Object> triggers = AppSpecValidator.asList(spec.get("triggers"));
        if (!triggers.isEmpty()) {
            html.append("<section class=\"panel soft\"><h3>触发器</h3><ul class=\"plain\">");
            for (Object item : triggers) {
                AppTriggerView trigger = new AppTriggerView(
                        AppSpecValidator.asString(AppSpecValidator.asMap(item).get("type")),
                        AppSpecValidator.asString(AppSpecValidator.asMap(item).get("key")),
                        AppSpecValidator.asMap(AppSpecValidator.asMap(item).get("config")),
                        true);
                html.append("<li><code>").append(escape(trigger.type())).append(":")
                        .append(escape(trigger.key())).append("</code></li>");
            }
            html.append("</ul></section>");
        }

        html.append("<footer>由 Forge 应用平台生成 · 访问策略在网关侧校验 · 产物不含任意脚本</footer>")
                .append("</body></html>");
        return html.toString();
    }

    private void renderChat(StringBuilder html, Map<String, Object> config) {
        String welcome = AppSpecValidator.asString(config.get("welcome"));
        html.append("<p class=\"welcome\">")
                .append(escape(welcome == null || welcome.isBlank() ? "你好，有什么可以帮你？" : welcome))
                .append("</p><div class=\"label\">推荐问题</div><ul class=\"questions\">");
        List<Object> questions = AppSpecValidator.asList(config.get("suggestedQuestions"));
        if (questions.isEmpty()) {
            html.append("<li class=\"muted\">未配置推荐问题</li>");
        } else {
            for (Object question : questions) {
                html.append("<li>").append(escape(String.valueOf(question))).append("</li>");
            }
        }
        html.append("</ul><a class=\"button\" href=\"").append(escape(properties.consoleBaseUrl()))
                .append("/ask\">打开问答工作台</a>")
                .append("<p class=\"hint\">问答由平台既有会话、检索与模型能力提供；本页只做入口，不内置模型调用。</p>");
    }

    private void renderForm(StringBuilder html, Map<String, Object> config) {
        html.append("<form class=\"form\">");
        for (Object item : AppSpecValidator.asList(config.get("fields"))) {
            Map<String, Object> field = AppSpecValidator.asMap(item);
            String key = String.valueOf(field.getOrDefault("key", "field"));
            String label = String.valueOf(field.getOrDefault("label", key));
            String type = String.valueOf(field.getOrDefault("type", "text"));
            boolean required = Boolean.parseBoolean(String.valueOf(field.getOrDefault("required", false)));
            html.append("<label class=\"field\"><span>").append(escape(label));
            if (required) {
                html.append("<b class=\"required\">*</b>");
            }
            html.append("</span>");
            if ("textarea".equals(type)) {
                html.append("<textarea rows=\"3\" disabled></textarea>");
            } else {
                html.append("<input type=\"text\" disabled>");
            }
            html.append("</label>");
        }
        String label = AppSpecValidator.asString(config.get("submitLabel"));
        html.append("<button type=\"button\" disabled>")
                .append(escape(label == null || label.isBlank() ? "提交" : label))
                .append("（触发器接口未接入）</button></form>")
                .append("<p class=\"hint\">")
                .append(escape(String.valueOf(config.getOrDefault("note",
                        "表单提交由 Webhook 触发器接管，平台不在页面内伪造提交成功。"))))
                .append("</p>");
    }

    private void renderTicket(StringBuilder html, Map<String, Object> config) {
        html.append("<div class=\"label\">问题分类</div><div class=\"chips\">");
        for (Object category : AppSpecValidator.asList(config.get("categories"))) {
            html.append("<span class=\"chip\">").append(escape(String.valueOf(category))).append("</span>");
        }
        html.append("</div><a class=\"button\" href=\"").append(escape(properties.consoleBaseUrl()))
                .append("/service/tickets\">打开工单工作台</a>")
                .append("<p class=\"hint\">")
                .append(escape(String.valueOf(config.getOrDefault("note",
                        "入口复用工单队列；创建后可在控制台工单工作台跟进。"))))
                .append("</p>");
    }

    private String writeJson(Object value) {
        try {
            return json.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("无法生成应用产物清单", ex);
        }
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String css() {
        return """
                :root{color-scheme:light}*{box-sizing:border-box}
                body{margin:0;background:#f4f6fb;color:#1b2233;font:15px/1.6 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC",sans-serif}
                .hero{padding:42px 32px 28px;background:linear-gradient(135deg,#1d2b53,#3157a4);color:#fff}
                .badge{display:inline-block;padding:2px 10px;border-radius:999px;background:rgba(255,255,255,.18);font-size:12px}
                h1{margin:12px 0 6px;font-size:30px}
                .desc{margin:0;color:#dbe4ff;max-width:720px}
                .meta{display:flex;gap:16px;flex-wrap:wrap;margin-top:16px;font-size:12px;color:#c7d4f7}
                .tabs{display:flex;gap:8px;padding:16px 32px 0}
                .tabs a{padding:6px 14px;border-radius:8px;background:#fff;color:#3157a4;text-decoration:none;font-size:13px}
                main{padding:16px 32px 8px;display:grid;gap:16px;max-width:920px}
                .panel{background:#fff;border:1px solid #e3e8f4;border-radius:14px;padding:22px 24px;margin:0 32px 16px;box-shadow:0 8px 24px rgba(29,43,83,.05)}
                main .panel{margin:0}
                .panel.soft{background:#fbfcff;margin:0 32px 16px}
                h2{margin:0 0 12px;font-size:20px}h3{margin:0 0 8px;font-size:16px}
                .welcome{margin:0 0 14px;font-size:16px}
                .label{margin:14px 0 8px;font-size:12px;letter-spacing:.08em;color:#7b86a3;text-transform:uppercase}
                .questions{margin:0;padding-left:18px;color:#2d3a5a}
                .questions li{margin:4px 0}
                .muted{color:#8a93a8}
                .button{display:inline-block;margin-top:16px;padding:9px 18px;border-radius:9px;background:#3157a4;color:#fff;text-decoration:none;font-size:14px}
                .button:hover{background:#244381}
                .hint{margin:12px 0 0;font-size:12px;color:#7b86a3}
                .form{display:grid;gap:12px;max-width:480px}
                .field{display:grid;gap:6px;font-size:13px;color:#44506d}
                .field input,.field textarea{border:1px solid #d9e0ef;border-radius:8px;padding:9px 10px;background:#f7f9fe;color:#5c6680}
                .required{color:#d4380d;margin-left:4px}
                button{border:0;border-radius:9px;padding:9px 18px;background:#e3e8f4;color:#7b86a3;font-size:14px;width:fit-content}
                .chips{display:flex;gap:8px;flex-wrap:wrap}
                .chip{padding:4px 12px;border-radius:999px;background:#eef3ff;color:#3157a4;font-size:13px}
                .plain{margin:0;padding-left:18px;color:#2d3a5a}
                code{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:12px;background:#eef3ff;padding:2px 6px;border-radius:5px;color:#244381}
                footer{padding:24px 32px 40px;color:#8a93a8;font-size:12px}
                """;
    }

    public record Artifact(String html, String manifestJson, Map<String, byte[]> files) {
    }
}
