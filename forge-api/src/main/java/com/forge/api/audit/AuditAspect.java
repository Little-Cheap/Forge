package com.forge.api.audit;

import com.forge.common.audit.Audited;
import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import com.forge.contracts.audit.AuditEventCommand;
import com.forge.spi.audit.AuditSink;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 写操作审计切面：方法成功或失败后落库，审计失败不影响业务结果，但会记录错误日志与指标。
 * P0 采用同步写入；Outbox 重试在 M1 引入。
 */
@Aspect
@Component
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    private final AuditSink auditSink;
    private final ForgeProperties properties;
    private final MeterRegistry meterRegistry;

    public AuditAspect(AuditSink auditSink, ForgeProperties properties, MeterRegistry meterRegistry) {
        this.auditSink = auditSink;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
    }

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint joinPoint, Audited audited) throws Throwable {
        long startedAt = System.nanoTime();
        try {
            Object result = joinPoint.proceed();
            record(audited, joinPoint, "success", null, 200, startedAt);
            return result;
        } catch (Throwable throwable) {
            int status = throwable instanceof ForgeException forgeException
                    ? forgeException.getStatus().value() : 500;
            String result = status == 401 || status == 403 ? "denied" : "error";
            String reason = throwable instanceof ForgeException forgeException
                    ? forgeException.getCode() : throwable.getClass().getSimpleName();
            record(audited, joinPoint, result, reason, status, startedAt);
            throw throwable;
        }
    }

    private void record(Audited audited, ProceedingJoinPoint joinPoint, String result, String reason,
                        int status, long startedAt) {
        if (!properties.audit().enabled()) {
            return;
        }
        TenantContext context = TenantContextHolder.current();
        if (context == null) {
            log.error("写操作缺少租户上下文，审计已跳过 action={}", audited.action());
            return;
        }
        try {
            HttpServletRequest request = currentRequest();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("method", joinPoint.getSignature().toShortString());
            detail.put("httpMethod", request == null ? null : request.getMethod());
            detail.put("path", request == null ? null : request.getRequestURI());
            detail.put("status", status);
            detail.put("durationMs", (System.nanoTime() - startedAt) / 1_000_000);
            AuditEventCommand event = new AuditEventCommand(
                    context.tenantId(),
                    OffsetDateTime.now(ZoneOffset.UTC),
                    "user",
                    context.userId() == null ? "unknown" : context.userId().toString(),
                    null,
                    null,
                    audited.action(),
                    audited.resourceType(),
                    resolveResourceId(audited, joinPoint.getArgs()),
                    result,
                    reason,
                    clientIp(request),
                    request == null ? null : request.getHeader("User-Agent"),
                    RequestContextHolder.requestId(),
                    RequestContextHolder.traceId(),
                    null,
                    null,
                    detail);
            auditSink.write(List.of(event));
        } catch (Exception ex) {
            meterRegistry.counter("forge_audit_write_failures_total").increment();
            log.error("审计写入失败 action={}", audited.action(), ex);
        }
    }

    private String resolveResourceId(Audited audited, Object[] args) {
        if (args == null) {
            return null;
        }
        int index = audited.resourceIdArg();
        if (index >= 0 && index < args.length && args[index] != null) {
            return args[index].toString();
        }
        for (Object arg : args) {
            if (arg instanceof UUID uuid) {
                return uuid.toString();
            }
        }
        return null;
    }

    private HttpServletRequest currentRequest() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
