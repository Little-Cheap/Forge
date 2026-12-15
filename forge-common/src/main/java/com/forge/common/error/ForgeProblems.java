package com.forge.common.error;

import java.net.URI;
import org.springframework.http.ProblemDetail;

/** 把业务异常转换为 RFC 9457 problem+json。 */
public final class ForgeProblems {

    private static final String TYPE_BASE = "https://forge.example.com/errors/";

    private ForgeProblems() {
    }

    public static ProblemDetail of(ForgeException ex, String instance, String traceId) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(ex.getStatus(), ex.getMessage());
        detail.setTitle(title(ex.getCode()));
        detail.setType(URI.create(TYPE_BASE + ex.getCode().toLowerCase().replace('_', '-')));
        if (instance != null && !instance.isBlank()) {
            detail.setInstance(URI.create(instance));
        }
        detail.setProperty("code", ex.getCode());
        if (traceId != null) {
            detail.setProperty("traceId", traceId);
        }
        detail.setProperty("errors", ex.getErrors());
        return detail;
    }

    private static String title(String code) {
        return switch (code) {
            case ErrorCodes.VALIDATION_FAILED, ErrorCodes.INVALID_ARGUMENT -> "Invalid request";
            case ErrorCodes.NOT_FOUND -> "Not found";
            case ErrorCodes.TENANT_CONTEXT_MISSING -> "Tenant context missing";
            case ErrorCodes.UNAUTHORIZED -> "Unauthorized";
            case ErrorCodes.FORBIDDEN -> "Forbidden";
            case ErrorCodes.FEATURE_NOT_ENABLED -> "Feature not enabled";
            case ErrorCodes.NOT_IMPLEMENTED -> "Not implemented";
            default -> "Internal error";
        };
    }
}
