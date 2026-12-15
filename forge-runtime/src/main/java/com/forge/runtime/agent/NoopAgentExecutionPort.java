package com.forge.runtime.agent;

import com.forge.common.error.ForgeException;
import com.forge.spi.agent.AgentExecutionPort;
import org.springframework.stereotype.Component;

/**
 * M0 占位执行引擎：接口先冻结，M3 由 agentscope HarnessAgent 适配实现替换。
 */
@Component
public class NoopAgentExecutionPort implements AgentExecutionPort {

    @Override
    public RunHandle start(RunSpec spec) {
        throw ForgeException.notImplemented("Agent 执行引擎将在 M3 里程碑接入 agentscope");
    }

    @Override
    public void cancel(String runId) {
        throw ForgeException.notImplemented("Agent 执行引擎将在 M3 里程碑接入 agentscope");
    }
}
