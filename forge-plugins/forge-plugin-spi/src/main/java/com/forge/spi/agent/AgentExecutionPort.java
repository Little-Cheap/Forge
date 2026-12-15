package com.forge.spi.agent;

import java.util.Map;

/**
 * Run 执行引擎 SPI：P0 由 agentscope HarnessAgent 适配实现，M3 提供。
 * 运行时状态机、租约、检查点由 Forge 自研，执行引擎只负责单次推理循环。
 */
public interface AgentExecutionPort {

    RunHandle start(RunSpec spec);

    void cancel(String runId);

    record RunSpec(
            String tenantId,
            String userId,
            String runId,
            String sessionId,
            String agentVersionId,
            Map<String, Object> input,
            String traceId) {
    }

    record RunHandle(String runId, String status, String checkpointRef) {
    }
}
