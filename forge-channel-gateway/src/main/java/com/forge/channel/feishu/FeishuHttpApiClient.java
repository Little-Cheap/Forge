package com.forge.channel.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.config.ChannelProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 飞书开放 API HTTP 客户端。base-url 可指向本地模拟服务，便于离线联调。
 * 令牌只在内存缓存，过期前 60 秒刷新；日志与异常都不包含 App Secret。
 */
@Component
public class FeishuHttpApiClient implements FeishuApiClient {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final ChannelProperties properties;
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();
    private final Map<String, CachedString> botCache = new ConcurrentHashMap<>();

    public FeishuHttpApiClient(WebClient.Builder builder, ObjectMapper objectMapper,
                               ChannelProperties properties) {
        this.webClient = builder.baseUrl(properties.feishuApiBaseUrl()).build();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public String tenantAccessToken(ChannelAppConfig app) {
        String key = app.appId() + ":" + fingerprint(app.appSecret());
        CachedToken cached = tokenCache.get(key);
        if (cached != null && cached.expiresAt() > System.currentTimeMillis() + 60_000L) {
            return cached.token();
        }
        Map<String, Object> body = Map.of("app_id", app.appId(), "app_secret", app.appSecret());
        JsonNode response = post("/open-apis/auth/v3/tenant_access_token/internal", body, null);
        JsonNode token = response.get("tenant_access_token");
        if (token == null || token.asText().isBlank()) {
            throw new FeishuApiException(-1, "飞书未返回 tenant_access_token");
        }
        long expire = response.path("expire").asLong(7200);
        tokenCache.put(key, new CachedToken(token.asText(),
                System.currentTimeMillis() + expire * 1000L));
        return token.asText();
    }

    @Override
    public FeishuUserProfile userProfile(ChannelAppConfig app, String openId) {
        JsonNode response = get("/open-apis/contact/v3/users/" + openId
                + "?user_id_type=open_id&department_id_type=open_department_id", app);
        JsonNode user = response.path("data").path("user");
        if (user.isMissingNode() || user.isNull()) {
            throw new FeishuApiException(404, "飞书未返回用户信息");
        }
        return new FeishuUserProfile(
                openId,
                text(user, "user_id"),
                text(user, "union_id"),
                text(user, "name"),
                text(user, "email"),
                text(user, "mobile"),
                firstNonBlank(text(user, "employee_no"), text(user, "job_number")));
    }

    @Override
    public String botOpenId(ChannelAppConfig app) {
        String key = app.appId();
        CachedString cached = botCache.get(key);
        if (cached != null && cached.expiresAt() > System.currentTimeMillis()) {
            return cached.value();
        }
        JsonNode response = get("/open-apis/bot/v3/info", app);
        String openId = text(response.path("data").path("bot"), "open_id");
        if (openId == null || openId.isBlank()) {
            throw new FeishuApiException(404, "飞书未返回机器人 open_id");
        }
        botCache.put(key, new CachedString(openId, System.currentTimeMillis() + 10 * 60_000L));
        return openId;
    }

    @Override
    public String sendText(ChannelAppConfig app, String receiveId, String receiveIdType, String text) {
        Map<String, Object> content = Map.of("text", text == null ? "" : text);
        return send(app, receiveId, receiveIdType, "text", toJson(content));
    }

    @Override
    public String sendCard(ChannelAppConfig app, String receiveId, String receiveIdType,
                           Map<String, Object> card) {
        return send(app, receiveId, receiveIdType, "interactive", toJson(card));
    }

    @Override
    public String chatName(ChannelAppConfig app, String chatId) {
        JsonNode response = get("/open-apis/im/v1/chats/" + chatId, app);
        return text(response.path("data"), "name");
    }

    private String send(ChannelAppConfig app, String receiveId, String receiveIdType,
                        String msgType, String content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("receive_id", receiveId);
        body.put("msg_type", msgType);
        body.put("content", content);
        JsonNode response = post("/open-apis/im/v1/messages?receive_id_type=" + receiveIdType,
                body, tenantAccessToken(app));
        String messageId = text(response.path("data"), "message_id");
        if (messageId == null || messageId.isBlank()) {
            throw new FeishuApiException(-1, "飞书未返回 message_id");
        }
        return messageId;
    }

    private JsonNode get(String uri, ChannelAppConfig app) {
        return execute(webClient.get().uri(uri)
                .header("Authorization", "Bearer " + tenantAccessToken(app))
                .accept(MediaType.APPLICATION_JSON));
    }

    private JsonNode post(String uri, Object body, String token) {
        WebClient.RequestBodySpec spec = webClient.post().uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON);
        if (token != null) {
            spec.header("Authorization", "Bearer " + token);
        }
        return execute(spec.bodyValue(body));
    }

    private JsonNode execute(WebClient.RequestHeadersSpec<?> spec) {
        JsonNode response;
        try {
            response = spec.retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(Duration.ofMillis(Math.max(properties.apiTimeoutMs(), 3000)));
        } catch (RuntimeException ex) {
            throw new FeishuApiException(-1, "调用飞书开放接口失败，请检查网络与回调出口：" + ex.getMessage());
        }
        if (response == null) {
            throw new FeishuApiException(-1, "飞书返回空响应");
        }
        int code = response.path("code").asInt(0);
        if (code != 0) {
            String message = response.path("msg").asText("飞书接口返回错误");
            throw new FeishuApiException(code, message);
        }
        return response;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new FeishuApiException(-1, "飞书消息内容序列化失败");
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private static String fingerprint(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.valueOf(secret).getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(digest).substring(0, 12);
        } catch (Exception ex) {
            return "unknown";
        }
    }

    private record CachedToken(String token, long expiresAt) {
    }

    private record CachedString(String value, long expiresAt) {
    }
}
