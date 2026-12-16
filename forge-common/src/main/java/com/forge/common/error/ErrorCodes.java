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

    // P1 知识问答闭环：只允许追加，禁止改变既有语义。
    public static final String KNOWLEDGE_BASE_NOT_FOUND = "KNOWLEDGE_BASE_NOT_FOUND";
    public static final String KNOWLEDGE_BASE_KEY_EXISTS = "KNOWLEDGE_BASE_KEY_EXISTS";
    public static final String DOCUMENT_NOT_FOUND = "DOCUMENT_NOT_FOUND";
    public static final String DOCUMENT_CONTENT_MISSING = "DOCUMENT_CONTENT_MISSING";
    public static final String INVALID_FILE_TYPE = "INVALID_FILE_TYPE";
    public static final String FILE_TOO_LARGE = "FILE_TOO_LARGE";
    public static final String EMPTY_DOCUMENT = "EMPTY_DOCUMENT";
    public static final String INGESTION_FAILED = "INGESTION_FAILED";
    public static final String SESSION_NOT_FOUND = "SESSION_NOT_FOUND";
    public static final String MESSAGE_NOT_FOUND = "MESSAGE_NOT_FOUND";
    public static final String INVALID_FEEDBACK = "INVALID_FEEDBACK";
    public static final String MODEL_ALIAS_NOT_FOUND = "MODEL_ALIAS_NOT_FOUND";
    public static final String MODEL_PROVIDER_ERROR = "MODEL_PROVIDER_ERROR";
    public static final String EMBEDDING_DIMENSION_MISMATCH = "EMBEDDING_DIMENSION_MISMATCH";
    public static final String MODEL_GATEWAY_UNAVAILABLE = "MODEL_GATEWAY_UNAVAILABLE";
    public static final String INVALID_PAGE_TOKEN = "INVALID_PAGE_TOKEN";

    // P1 工单闭环：只允许追加，禁止改变既有语义。
    public static final String TICKET_NOT_FOUND = "TICKET_NOT_FOUND";
    public static final String TICKET_TRANSITION_INVALID = "TICKET_TRANSITION_INVALID";
    public static final String TICKET_ASSIGNEE_INVALID = "TICKET_ASSIGNEE_INVALID";
    public static final String TICKET_CONTEXT_MISSING = "TICKET_CONTEXT_MISSING";

    // P1 飞书渠道：只允许追加，禁止改变既有语义。
    public static final String MEMBER_NOT_FOUND = "MEMBER_NOT_FOUND";
    public static final String CHANNEL_APP_NOT_FOUND = "CHANNEL_APP_NOT_FOUND";
    public static final String CHANNEL_APP_DISABLED = "CHANNEL_APP_DISABLED";
    public static final String CHANNEL_CONFIG_INCOMPLETE = "CHANNEL_CONFIG_INCOMPLETE";
    public static final String CHANNEL_SECRET_KEY_MISSING = "CHANNEL_SECRET_KEY_MISSING";
    public static final String CHANNEL_SIGNATURE_INVALID = "CHANNEL_SIGNATURE_INVALID";
    public static final String CHANNEL_DECRYPT_FAILED = "CHANNEL_DECRYPT_FAILED";
    public static final String CHANNEL_EVENT_INVALID = "CHANNEL_EVENT_INVALID";
    public static final String CHANNEL_IDENTITY_UNBOUND = "CHANNEL_IDENTITY_UNBOUND";
    public static final String CHANNEL_GROUP_UNAUTHORIZED = "CHANNEL_GROUP_UNAUTHORIZED";
    public static final String CHANNEL_FEISHU_API_ERROR = "CHANNEL_FEISHU_API_ERROR";
    public static final String CHANNEL_TEST_FAILED = "CHANNEL_TEST_FAILED";

    // P2 报表与看板：只允许追加，禁止改变既有语义。
    public static final String REPORT_TEMPLATE_NOT_FOUND = "REPORT_TEMPLATE_NOT_FOUND";
    public static final String REPORT_PARAMETER_INVALID = "REPORT_PARAMETER_INVALID";
    public static final String REPORT_SCHEDULE_NOT_FOUND = "REPORT_SCHEDULE_NOT_FOUND";
    public static final String REPORT_SCHEDULE_NAME_EXISTS = "REPORT_SCHEDULE_NAME_EXISTS";
    public static final String REPORT_RUN_NOT_FOUND = "REPORT_RUN_NOT_FOUND";
    public static final String REPORT_SEND_FAILED = "REPORT_SEND_FAILED";

    private ErrorCodes() {
    }
}
