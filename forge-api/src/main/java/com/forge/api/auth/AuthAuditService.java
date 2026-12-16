package com.forge.api.auth;

import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.audit.AuditEventCommand;
import com.forge.spi.audit.AuditSink;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 认证审计：登录成功/失败、登出、CSRF 与越权尝试。
 * 审计失败只告警，不阻断登录流程；detail 中不写密码、令牌或完整邮箱。
 */
@Service
public class AuthAuditService {

    private static final Logger log = LoggerFactory.getLogger(AuthAuditService.class);

    private final AuditSink auditSink;
    private final ForgeProperties properties;

    public AuthAuditService(AuditSink auditSink, ForgeProperties properties) {
        this.auditSink = auditSink;
        this.properties = properties;
    }

    public void loginSucceeded(TenantContext context, String method) {
        record(context, "auth.login", "session", context.sessionId(), "success", null,
                Map.of("method", method, "userId", context.userId().toString()));
    }

    public void loginFailed(TenantContext context, String email, String reason) {
        record(context, "auth.login.failed", "session", null, "denied", reason,
                Map.of("email", maskEmail(email)));
    }

    public void logout(TenantContext context) {
        record(context, "auth.logout", "session", context.sessionId(), "success", null,
                Map.of("method", context.authMethod() == null ? "unknown" : context.authMethod()));
    }

    public void denied(TenantContext context, String path, String reason) {
        record(context, "authz.denied", "request", path, "denied", reason,
                Map.of("path", path));
    }

    private void record(TenantContext context, String action, String resourceType, String resourceId,
                        String result, String reason, Map<String, Object> detail) {
        if (!properties.audit().enabled() || context == null || context.tenantId() == null) {
            return;
        }
        TenantContext previous = TenantContextHolder.current();
        TenantContextHolder.set(context);
        try {
            HttpServletRequest request = currentRequest();
            AuditEventCommand event = new AuditEventCommand(
                    context.tenantId(),
                    OffsetDateTime.now(ZoneOffset.UTC),
                    "user",
                    context.userId() == null ? "anonymous" : context.userId().toString(),
                    context.displayName(),
                    null,
                    action,
                    resourceType,
                    resourceId,
                    result,
                    reason,
                    clientIp(request),
                    request == null ? null : request.getHeader("User-Agent"),
                    com.forge.common.web.RequestContextHolder.requestId(),
                    com.forge.common.web.RequestContextHolder.traceId(),
                    null,
                    null,
                    detail);
            auditSink.write(List.of(event));
        } catch (Exception ex) {
            log.warn("认证审计写入失败 action={}：{}", action, ex.getMessage());
        } finally {
            if (previous == null) {
                TenantContextHolder.clear();
            } else {
                TenantContextHolder.set(previous);
            }
        }
    }

    private static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "unknown";
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + email.substring(Math.max(at, 0));
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    private static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /** 供测试与排障使用：不写敏感信息的稳定摘要。 */
    private static HttpServletRequest currentRequest() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            return servlet.getRequest();
        }
        return null;
    }
}
