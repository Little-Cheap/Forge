package com.forge.channel.wecom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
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
 * 企业微信服务端 API HTTP 客户端。base-url 可指向本地模拟服务，便于离线联调。
 * access_token 只在内存缓存，过期前 60 秒刷新；日志与异常都不包含 Secret。
 */
@Component
public class WeComHttpApiClient implements WeComApiClient {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final ChannelProperties properties;
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();

    public WeComHttpApiClient(WebClient.Builder builder, ObjectMapper objectMapper,
                              ChannelProperties properties, WeComProperties weComProperties) {
        this.webClient = builder.baseUrl(weComProperties.apiBaseUrl()).build();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public String accessToken(WeComAppConfig app) {
        String key = app.corpId() + ":" + app.agentId() + ":" + fingerprint(app.secret());
        CachedToken cached = tokenCache.get(key);
        if (cached != null && cached.expiresAt() > System.currentTimeMillis() + 60_000L) {
            return cached.token();
        }
        JsonNode response = get("/cgi-bin/gettoken?corpid=" + urlEncode(app.corpId())
                + "&corpsecret=" + urlEncode(app.secret()));
        String token = text(response, "access_token");
        if (token == null || token.isBlank()) {
            throw new WeComApiException(-1, "企业微信未返回 access_token");
        }
        long expire = response.path("expires_in").asLong(7200);
        tokenCache.put(key, new CachedToken(token, System.currentTimeMillis() + expire * 1000L));
        return token;
    }

    @Override
    public WeComUser userProfile(WeComAppConfig app, String userId) {
        JsonNode response = get("/cgi-bin/user/get?access_token=" + urlEncode(accessToken(app))
                + "&userid=" + urlEncode(userId));
        return new WeComUser(
                text(response, "userid") == null ? userId : text(response, "userid"),
                text(response, "name"),
                text(response, "alias"),
                text(response, "email"),
                text(response, "mobile"),
                response.path("status").asInt(1));
    }

    @Override
    public String agentName(WeComAppConfig app) {
        JsonNode response = get("/cgi-bin/agent/get?access_token=" + urlEncode(accessToken(app))
                + "&agentid=" + app.agentId());
        JsonNode agent = response.path("data").isMissingNode() ? response : response.path("data");
        String name = text(agent, "name");
        if ((name == null || name.isBlank()) && text(response, "name") == null) {
            throw new WeComApiException(404, "企业微信未返回应用信息");
        }
        return name == null ? text(response, "name") : name;
    }

    @Override
    public String sendText(WeComAppConfig app, String receiveIdType, String receiveId, String text) {
        return send(app, receiveIdType, receiveId, "text",
                Map.of("content", text == null ? "" : text));
    }

    @Override
    public String sendMarkdown(WeComAppConfig app, String receiveIdType, String receiveId,
                               String markdown) {
        return send(app, receiveIdType, receiveId, "markdown",
                Map.of("content", markdown == null ? "" : markdown));
    }

    @Override
    public String sendTemplateCard(WeComAppConfig app, String receiveIdType, String receiveId,
                                   Map<String, Object> card) {
        return send(app, receiveIdType, receiveId, "template_card", card);
    }

    private String send(WeComAppConfig app, String receiveIdType, String receiveId, String msgType,
                        Map<String, Object> content) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean chat = CHAT_ID.equals(receiveIdType);
        if (chat) {
            body.put("chatid", receiveId);
        } else {
            body.put("touser", receiveId);
        }
        body.put("msgtype", msgType);
        if (msgType.startsWith("template_")) {
            body.put("template_card", content);
        } else {
            body.put(msgType, content);
        }
        if (!chat) {
            body.put("agentid", app.agentId());
        }
        String uri = chat ? "/cgi-bin/appchat/send?access_token=" + urlEncode(accessToken(app))
                : "/cgi-bin/message/send?access_token=" + urlEncode(accessToken(app));
        JsonNode response = post(uri, body);
        String messageId = text(response, "msgid");
        if (messageId == null || messageId.isBlank()) {
            // 部分接口（appchat）不返回 msgid，用本地 trace 标识代替，仍视为发送成功。
            messageId = "wecom-" + System.currentTimeMillis();
        }
        return messageId;
    }

    private JsonNode get(String uri) {
        return execute(webClient.get().uri(uri).accept(MediaType.APPLICATION_JSON));
    }

    private JsonNode post(String uri, Object body) {
        return execute(webClient.post().uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(body));
    }

    private JsonNode execute(WebClient.RequestHeadersSpec<?> spec) {
        JsonNode response;
        try {
            response = spec.retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(Duration.ofMillis(Math.max(properties.apiTimeoutMs(), 3000)));
        } catch (RuntimeException ex) {
            throw new WeComApiException(-1, "调用企业微信接口失败，请检查网络与出口：" + ex.getMessage());
        }
        if (response == null) {
            throw new WeComApiException(-1, "企业微信返回空响应");
        }
        int code = response.path("errcode").asInt(0);
        if (code != 0) {
            throw new WeComApiException(code, response.path("errmsg").asText("企业微信接口返回错误"));
        }
        return response;
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String urlEncode(String value) {
        return java.net.URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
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
}
