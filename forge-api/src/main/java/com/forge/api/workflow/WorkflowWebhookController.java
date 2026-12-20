package com.forge.api.workflow;

import com.forge.api.auth.TenantDirectory;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.workflow.WorkflowDtos.WorkflowWebhookResponse;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开 Webhook 入口：路径携带租户短码，由 HMAC 签名鉴权（不使用控制台会话/CSRF）。
 * 租户解析后所有业务查询仍在 RLS 上下文中执行。
 */
@RestController
@RequestMapping("/api/v1/webhooks")
public class WorkflowWebhookController {

    private final TenantDirectory tenantDirectory;
    private final WorkflowWebhookService webhookService;

    public WorkflowWebhookController(TenantDirectory tenantDirectory,
                                     WorkflowWebhookService webhookService) {
        this.tenantDirectory = tenantDirectory;
        this.webhookService = webhookService;
    }

    @PostMapping("/tenants/{tenantCode}/workflows/{workflowKey}/triggers/{triggerKey}")
    public ResponseEntity<WorkflowWebhookResponse> receive(
            @PathVariable String tenantCode,
            @PathVariable String workflowKey,
            @PathVariable String triggerKey,
            @RequestHeader(value = "X-Forge-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Forge-Signature", required = false) String signature,
            @RequestHeader(value = "X-Forge-Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Forge-Delivery-Id", required = false) String deliveryId,
            @RequestBody(required = false) byte[] rawBody) {
        TenantDirectory.TenantRef tenant = tenantDirectory.requireActive(tenantCode);
        TenantContext context = new TenantContext(tenant.id(), null, null, Set.of("system"), Set.of(),
                IsolationLevel.L0, RequestContextHolder.traceId());
        TenantContextHolder.set(context);
        try {
            String key = idempotencyKey == null || idempotencyKey.isBlank() ? deliveryId : idempotencyKey;
            WorkflowWebhookResponse response = webhookService.handle(workflowKey, triggerKey, timestamp,
                    signature, key, rawBody);
            return ResponseEntity.status(response.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                    .body(response);
        } finally {
            TenantContextHolder.clear();
        }
    }
}
