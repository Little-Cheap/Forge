package com.forge.common.mcp;

/** MCP 传输/协议错误：code 稳定，retryable 决定运行时是否自动重试。 */
public class McpTransportException extends RuntimeException {

    private final String code;
    private final boolean retryable;

    public McpTransportException(String code, boolean retryable, String message) {
        super(message);
        this.code = code;
        this.retryable = retryable;
    }

    public String getCode() {
        return code;
    }

    public boolean isRetryable() {
        return retryable;
    }
}
