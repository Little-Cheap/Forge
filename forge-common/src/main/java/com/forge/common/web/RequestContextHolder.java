package com.forge.common.web;

import java.util.UUID;
import org.slf4j.MDC;

/**
 * 请求级关联标识。日志、审计、错误响应都从这里取 traceId/requestId。
 */
public final class RequestContextHolder {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String TRACEPARENT_HEADER = "traceparent";
    public static final String MDC_REQUEST_ID = "requestId";
    public static final String MDC_TRACE_ID = "traceId";
    public static final String MDC_TENANT_ID = "tenantId";

    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();

    private RequestContextHolder() {
    }

    public static void set(String requestId, String traceId) {
        REQUEST_ID.set(requestId);
        TRACE_ID.set(traceId);
        MDC.put(MDC_REQUEST_ID, requestId);
        MDC.put(MDC_TRACE_ID, traceId);
    }

    public static String requestId() {
        return REQUEST_ID.get();
    }

    public static String traceId() {
        String traceId = TRACE_ID.get();
        if (traceId != null) {
            return traceId;
        }
        String fromMdc = MDC.get(MDC_TRACE_ID);
        return fromMdc != null ? fromMdc : newTraceId();
    }

    public static void clear() {
        REQUEST_ID.remove();
        TRACE_ID.remove();
        MDC.remove(MDC_REQUEST_ID);
        MDC.remove(MDC_TRACE_ID);
    }

    public static String newRequestId() {
        return "req_" + UUID.randomUUID().toString().replace("-", "");
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 解析 W3C traceparent，返回 32 位 trace-id；格式不合法则生成新的。 */
    public static String traceIdFromTraceparent(String traceparent) {
        if (traceparent == null) {
            return newTraceId();
        }
        String[] parts = traceparent.split("-");
        if (parts.length < 4 || parts[1].length() != 32) {
            return newTraceId();
        }
        return parts[1];
    }

    public static String resolveRequestId(String header) {
        return header == null || header.isBlank() ? newRequestId() : header.trim();
    }
}
