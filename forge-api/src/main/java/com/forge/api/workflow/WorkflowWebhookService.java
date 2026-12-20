package com.forge.api.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.api.workflow.WorkflowStore.WebhookTriggerRow;
import com.forge.common.audit.Audited;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.mcp.CredentialCipher;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerRequest;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowTriggerResult;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowWebhookResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Webhook 触发器：校验时间戳与 HMAC-SHA256 签名后，转交运行时幂等创建 Run。
 * 签名算法：X-Forge-Signature = "sha256=" + hex(HMAC-SHA256(secret, timestamp + "." + rawBody))。
 */
@Service
public class WorkflowWebhookService {

    private static final int DEFAULT_MAX_SKEW_SECONDS = 300;

    private final WorkflowStore store;
    private final WorkflowRuntimeClient runtimeClient;
    private final CredentialCipher cipher;
    private final ObjectMapper json;

    public WorkflowWebhookService(WorkflowStore store, WorkflowRuntimeClient runtimeClient,
                                  CredentialCipher mcpCredentialCipher, ObjectMapper json) {
        this.store = store;
        this.runtimeClient = runtimeClient;
        this.cipher = mcpCredentialCipher;
        this.json = json;
    }

    @Audited(action = "workflow.webhook.received", resourceType = "workflow")
    public WorkflowWebhookResponse handle(String workflowKey, String triggerKey, String timestamp,
                                          String signature, String idempotencyKey, byte[] rawBody) {
        TenantContext tenant = TenantContextHolder.require();
        WebhookTriggerRow trigger = store.findWebhookTrigger(workflowKey, triggerKey);
        if (trigger == null) {
            throw ForgeException.notFound("WORKFLOW_WEBHOOK_NOT_FOUND", "Webhook 触发器不存在或工作流尚未发布");
        }
        Map<String, Object> config = readMap(trigger.config());
        int maxSkew = intValue(config.get("maxSkewSeconds"), DEFAULT_MAX_SKEW_SECONDS);
        long ts;
        try {
            ts = Long.parseLong(timestamp == null ? "" : timestamp.trim());
        } catch (NumberFormatException ex) {
            throw new ForgeException("WEBHOOK_TIMESTAMP_INVALID", HttpStatus.UNAUTHORIZED,
                    "Webhook 时间戳缺失或不合法");
        }
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - ts) > maxSkew) {
            throw new ForgeException("WEBHOOK_TIMESTAMP_EXPIRED", HttpStatus.UNAUTHORIZED,
                    "Webhook 时间戳超出允许窗口");
        }
        if (trigger.secretCiphertext() == null) {
            throw new ForgeException("WEBHOOK_SIGNATURE_INVALID", HttpStatus.UNAUTHORIZED,
                    "Webhook 密钥未配置，无法验签");
        }
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        String payloadToSign = timestamp.trim() + "." + new String(body, StandardCharsets.UTF_8);
        String expected = hmacSha256Hex(cipher.decrypt(trigger.secretCiphertext()), payloadToSign);
        String provided = signature == null ? "" : signature.trim();
        if (provided.startsWith("sha256=")) {
            provided = provided.substring("sha256=".length());
        }
        if (!constantTimeEquals(expected, provided.toLowerCase(java.util.Locale.ROOT))) {
            throw new ForgeException("WEBHOOK_SIGNATURE_INVALID", HttpStatus.UNAUTHORIZED,
                    "Webhook 签名校验失败");
        }
        Map<String, Object> payload = parsePayload(body);
        WorkflowTriggerRequest request = new WorkflowTriggerRequest("webhook", trigger.triggerKey(),
                idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.trim(),
                payload, null);
        WorkflowTriggerResult result = runtimeClient.trigger(tenant, trigger.workflowId(), request);
        return new WorkflowWebhookResponse(result.run().id(), result.run().status(), result.created(),
                !result.created());
    }

    private Map<String, Object> parsePayload(byte[] body) {
        if (body.length == 0) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = json.readValue(body, new TypeReference<Map<String, Object>>() {
            });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ex) {
            throw ForgeException.badRequest("WEBHOOK_BODY_INVALID", "Webhook 请求体必须是 JSON 对象");
        }
    }

    private String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "Webhook 签名计算失败", ex);
        }
    }

    private boolean constantTimeEquals(String expected, String provided) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private int intValue(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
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
}
