package com.forge.common.error;

/**
 * 稳定的错误码。对外契约见 docs/architecture/08-data-model-api.md 第 10.2 节。
 * 新增错误码只允许追加，禁止改变既有语义。
 */
public final class ErrorCodes {

    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String INVALID_ARGUMENT = "INVALID_ARGUMENT";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String TENANT_CONTEXT_MISSING = "TENANT_CONTEXT_MISSING";
    public static final String TENANT_MISMATCH = "TENANT_MISMATCH";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String FEATURE_NOT_ENABLED = "FEATURE_NOT_ENABLED";
    public static final String NOT_IMPLEMENTED = "NOT_IMPLEMENTED";
    public static final String RLS_TRANSACTION_REQUIRED = "RLS_TRANSACTION_REQUIRED";
    public static final String AUDIT_WRITE_FAILED = "AUDIT_WRITE_FAILED";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private ErrorCodes() {
    }
}
