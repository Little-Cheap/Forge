package com.forge.api.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * OIDC 协议客户端：发现文档、授权跳转与授权码兑换。
 * 只接受配置中 issuer 的元数据，不根据用户输入拼接任意地址。
 */
@Component
public class OidcProviderClient {

    private static final Logger log = LoggerFactory.getLogger(OidcProviderClient.class);

    private final ObjectMapper objectMapper;
    private final ForgeProperties properties;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final Map<String, ProviderMetadata> metadataCache = new ConcurrentHashMap<>();

    public OidcProviderClient(ObjectMapper objectMapper, ForgeProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public ProviderMetadata metadata(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            throw ForgeException.badRequest("OIDC_NOT_CONFIGURED", "OIDC issuer 未配置");
        }
        return metadataCache.computeIfAbsent(issuer, this::loadMetadata);
    }

    private ProviderMetadata loadMetadata(String issuer) {
        String discovery = issuer.replaceAll("/+$", "") + "/.well-known/openid-configuration";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(discovery))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("发现文档返回 HTTP " + response.statusCode());
            }
            JsonNode body = objectMapper.readTree(response.body());
            // 发现文档必须由配置的 issuer 自己声明，防止 issuer 混淆攻击。
            String declaredIssuer = body.path("issuer").asText("");
            if (!issuer.equals(declaredIssuer)) {
                throw new IllegalStateException("发现文档 issuer 与配置不一致");
            }
            String authEndpoint = body.path("authorization_endpoint").asText("");
            String tokenEndpoint = body.path("token_endpoint").asText("");
            String jwksUri = body.path("jwks_uri").asText("");
            if (authEndpoint.isBlank() || tokenEndpoint.isBlank() || jwksUri.isBlank()) {
                throw new IllegalStateException("发现文档缺少 authorization/token/jwks 端点");
            }
            return new ProviderMetadata(authEndpoint, tokenEndpoint, jwksUri);
        } catch (Exception ex) {
            throw ForgeException.internal("OIDC_DISCOVERY_FAILED",
                    "无法读取 OIDC 提供方元数据，请检查 issuer 配置", ex);
        }
    }

    public String authorizationUrl(String issuer, String state, String nonce, String codeChallenge) {
        ForgeProperties.Oidc oidc = properties.auth().oidc();
        ProviderMetadata metadata = metadata(issuer);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("response_type", "code");
        params.put("client_id", oidc.clientId());
        params.put("redirect_uri", oidc.redirectUri());
        params.put("scope", oidc.scopes());
        params.put("state", state);
        params.put("nonce", nonce);
        params.put("code_challenge", codeChallenge);
        params.put("code_challenge_method", "S256");
        return metadata.authorizationEndpoint() + (metadata.authorizationEndpoint().contains("?") ? "&" : "?")
                + form(params);
    }

    public String exchangeCode(String issuer, String code, String codeVerifier) {
        ForgeProperties.Oidc oidc = properties.auth().oidc();
        ProviderMetadata metadata = metadata(issuer);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("grant_type", "authorization_code");
        params.put("code", code);
        params.put("client_id", oidc.clientId());
        params.put("redirect_uri", oidc.redirectUri());
        params.put("code_verifier", codeVerifier);
        if (oidc.clientSecret() != null && !oidc.clientSecret().isBlank()) {
            params.put("client_secret", oidc.clientSecret());
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(metadata.tokenEndpoint()))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(form(params)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("OIDC 兑换授权码失败 HTTP {}", response.statusCode());
                throw ForgeException.unauthorized("OIDC 登录失败，请重试");
            }
            JsonNode body = objectMapper.readTree(response.body());
            String idToken = body.path("id_token").asText("");
            if (idToken.isBlank()) {
                throw ForgeException.unauthorized("OIDC 响应缺少 id_token");
            }
            return idToken;
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw ForgeException.internal("OIDC_TOKEN_EXCHANGE_FAILED", "OIDC 授权码兑换失败", ex);
        }
    }

    private static String form(Map<String, String> params) {
        StringJoiner joiner = new StringJoiner("&");
        params.forEach((key, value) -> joiner.add(encode(key) + "=" + encode(value == null ? "" : value)));
        return joiner.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record ProviderMetadata(String authorizationEndpoint, String tokenEndpoint, String jwksUri) {
    }
}
