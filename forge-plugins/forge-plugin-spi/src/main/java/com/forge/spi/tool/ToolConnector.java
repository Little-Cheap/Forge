package com.forge.spi.tool;

import java.util.List;
import java.util.Map;

/** 工具连接器 SPI：MCP / OpenAPI / 内置 HTTP 等实现共用。 */
public interface ToolConnector {

    boolean supports(String toolRef);

    List<ToolDescriptor> discover();

    ToolResult invoke(ToolInvocation invocation);

    record ToolDescriptor(
            String toolRef,
            String name,
            String description,
            Map<String, Object> inputSchema,
            String riskLevel) {
    }

    record ToolInvocation(
            String toolRef,
            String runId,
            String stepKey,
            Map<String, Object> arguments,
            String credentialLeaseId) {
    }

    record ToolResult(String status, String resultRef, Map<String, Object> output, String errorCode) {
    }
}
