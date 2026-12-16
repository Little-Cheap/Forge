package com.forge.api.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.CredentialCipher;
import com.forge.common.mcp.EgressGuard;
import com.forge.common.tenant.TenantContext;
import com.forge.contracts.mcp.McpDtos.CredentialLeaseView;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * MCP 凭据托管：AES-GCM 密文落库，执行瞬间解密，只签发短期一次性租约。
 * OAuth2 client_credentials 在租约签发时换取短期 access token。
 */
@Service
public class McpCredentialService {

    private final CredentialCipher cipher;
    private final McpStore store;
    private final ObjectMapper json;
    private final ForgeProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public McpCredentialService(CredentialCipher cipher, McpStore store, ObjectMapper json,
                                ForgeProperties properties) {
        this.cipher = cipher;
        this.store = store;
        this.json = json;
        this.properties = properties;
    }

    /** 注册/更新时保存密文；返回脱敏后的 authConfig。 */
    public SavedCredential saveSecret(TenantContext tenant, String serverKey, String authType,
                                      String secret, Map<String, Object> authConfig) {
        if ("none".equals(authType)) {
            if (secret != null && !secret.isBlank()) {
                throw ForgeException.badRequest("MCP_SECRET_UNEXPECTED", "authType=none 不应提交 secret");
            }
            return new SavedCredential(null, sanitize(authConfig));
        }
        if (secret == null || secret.isBlank()) {
            throw ForgeException.badRequest("MCP_SECRET_REQUIRED", "该鉴权方式必须提交 secret");
        }
        UUID credentialId = UUID.randomUUID();
        String name = "mcp/" + serverKey + "/" + authType + "/" + credentialId.toString().substring(0, 8);
        store.insertCredential(credentialId, tenant.tenantId(), name, authType,
                cipher.encrypt(secret), CredentialCipher.fingerprint(secret));
        Map<String, Object> safe = sanitize(authConfig);
        safe.put("secretMasked", CredentialCipher.mask(secret));
        return new SavedCredential(credentialId, safe);
    }

    public SavedCredential rotate(TenantContext tenant, UUID credentialId, String authType,
                                  String secret, Map<String, Object> authConfig) {
        if (secret == null || secret.isBlank()) {
            return new SavedCredential(credentialId, sanitize(authConfig));
        }
        McpStore.CredentialRow existing = store.findCredential(credentialId);
        if (existing == null) {
            throw ForgeException.notFound("MCP_CREDENTIAL_NOT_FOUND", "凭据不存在或不属于当前租户");
        }
        store.updateCredential(credentialId, cipher.encrypt(secret), CredentialCipher.fingerprint(secret));
        Map<String, Object> safe = sanitize(authConfig);
        safe.put("secretMasked", CredentialCipher.mask(secret));
        return new SavedCredential(credentialId, safe);
    }

    public String masked(McpStore.ServerRow server) {
        Map<String, Object> config = readMap(server.authConfig());
        Object masked = config.get("secretMasked");
        return masked == null ? null : String.valueOf(masked);
    }

    /** 运行时短期租约：返回材料与可直接注入的 HTTP Header。 */
    @org.springframework.transaction.annotation.Transactional
    public CredentialLeaseView lease(TenantContext tenant, McpStore.ServerRow server, String purpose,
                                     String runId, String toolRef) {
        if ("none".equals(server.authType())) {
            return new CredentialLeaseView(UUID.randomUUID().toString(), null,
                    OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(60).toString(), "none", null, null, Map.of());
        }
        if (server.secretRef() == null) {
            throw new ForgeException("MCP_CREDENTIAL_MISSING", org.springframework.http.HttpStatus.CONFLICT,
                    "连接器未绑定凭据");
        }
        UUID credentialUuid;
        try {
            credentialUuid = UUID.fromString(server.secretRef());
        } catch (RuntimeException ex) {
            throw new ForgeException("MCP_CREDENTIAL_MISSING", org.springframework.http.HttpStatus.CONFLICT,
                    "连接器凭据引用不合法");
        }
        McpStore.CredentialRow credential = store.findCredential(credentialUuid);
        if (credential == null) {
            throw ForgeException.notFound("MCP_CREDENTIAL_NOT_FOUND", "凭据不存在或不属于当前租户");
        }
        String plaintext;
        try {
            plaintext = cipher.decrypt(credential.ciphertext());
        } catch (RuntimeException ex) {
            throw new ForgeException("MCP_CREDENTIAL_DECRYPT_FAILED",
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "凭据解密失败，请检查主密钥是否一致");
        }
        String type;
        String headerName;
        String material = plaintext;
        if ("oauth2_client_credentials".equals(server.authType())) {
            material = oauthToken(server, plaintext);
            type = "oauth2_access_token";
            headerName = "Authorization";
        } else if ("api_key".equals(server.authType())) {
            type = "api_key";
            headerName = "X-API-Key";
        } else {
            type = "bearer_token";
            headerName = "Authorization";
        }
        String value = "Authorization".equals(headerName) ? "Bearer " + material : material;
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC)
                .plusSeconds(Math.max(10, properties.mcp().credentialLeaseSeconds()));
        UUID leaseId = UUID.randomUUID();
        store.insertLease(leaseId, tenant.tenantId(), credential.id(), runId, toolRef, purpose, expiresAt);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(headerName, value);
        return new CredentialLeaseView(leaseId.toString(), credential.id().toString(),
                expiresAt.toString(), type, material, headerName, headers);
    }

    private String oauthToken(McpStore.ServerRow server, String clientSecret) {
        Map<String, Object> config = readMap(server.authConfig());
        String tokenUrl = String.valueOf(config.getOrDefault("tokenUrl", ""));
        String clientId = String.valueOf(config.getOrDefault("clientId", ""));
        if (tokenUrl.isBlank() || clientId.isBlank()) {
            throw ForgeException.badRequest("MCP_OAUTH_CONFIG_INCOMPLETE",
                    "OAuth2 需要 authConfig.tokenUrl 与 authConfig.clientId");
        }
        EgressGuard.Decision decision = EgressGuard.validate(tokenUrl,
                java.util.Arrays.asList(server.allowedHosts()),
                "local".equals(properties.env()) && properties.mcp().allowLocalEndpoints());
        if (!decision.allowed()) {
            throw new ForgeException("EGRESS_BLOCKED", org.springframework.http.HttpStatus.FORBIDDEN,
                    "OAuth token 端点被出网策略拒绝：" + decision.reason());
        }
        String scopes = config.get("scopes") instanceof java.util.List<?> list
                ? String.join(" ", list.stream().map(String::valueOf).toList()) : "";
        String form = "grant_type=client_credentials"
                + "&client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                + "&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)
                + (scopes.isBlank() ? "" : "&scope=" + URLEncoder.encode(scopes, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
                .timeout(Duration.ofSeconds(Math.max(2, properties.mcp().requestTimeoutSeconds())))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new ForgeException("MCP_OAUTH_TOKEN_FAILED",
                        org.springframework.http.HttpStatus.BAD_GATEWAY,
                        "获取 OAuth token 失败（HTTP " + response.statusCode() + "）");
            }
            Map<String, Object> body = json.readValue(response.body(),
                    new TypeReference<Map<String, Object>>() {
                    });
            Object accessToken = body.get("access_token");
            if (accessToken == null || String.valueOf(accessToken).isBlank()) {
                throw new ForgeException("MCP_OAUTH_TOKEN_FAILED",
                        org.springframework.http.HttpStatus.BAD_GATEWAY, "OAuth 响应缺少 access_token");
            }
            return String.valueOf(accessToken);
        } catch (ForgeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ForgeException("MCP_OAUTH_TOKEN_FAILED", org.springframework.http.HttpStatus.BAD_GATEWAY,
                    "获取 OAuth token 失败：" + ex.getMessage());
        }
    }

    public Map<String, String> authHeaders(TenantContext tenant, McpStore.ServerRow server) {
        if ("none".equals(server.authType())) {
            return Map.of();
        }
        CredentialLeaseView lease = lease(tenant, server, "discover", null, "*");
        return lease.headers();
    }

    private Map<String, Object> sanitize(Map<String, Object> authConfig) {
        Map<String, Object> safe = authConfig == null ? new LinkedHashMap<>() : new LinkedHashMap<>(authConfig);
        safe.keySet().removeIf(key -> {
            String normalized = key.toLowerCase(Locale.ROOT);
            return normalized.equals("secret") || normalized.equals("password")
                    || normalized.equals("token") || normalized.equals("apikey")
                    || normalized.endsWith("secret") || normalized.endsWith("password")
                    || normalized.endsWith("apikey");
        });
        return safe;
    }

    private Map<String, Object> readMap(String value) {
        if (value == null || value.isBlank()) {
            return Map.of();
        }
        try {
            return json.readValue(value, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }

    public record SavedCredential(UUID credentialId, Map<String, Object> authConfig) {
    }
}
