package com.forge.spi.sandbox;

import java.util.Map;

/** 沙箱生命周期 SPI：P0 目标实现为 Kubernetes + gVisor，本里程碑只冻结接口。 */
public interface SandboxProvider {

    SandboxHandle create(SandboxSpec spec);

    SandboxStatus status(String sandboxId);

    void destroy(String sandboxId);

    record SandboxSpec(
            String tenantId,
            String runId,
            String image,
            Map<String, String> env,
            double cpuLimit,
            long memoryLimitMb,
            int ttlSeconds) {
    }

    record SandboxHandle(String sandboxId, String endpoint) {
    }

    record SandboxStatus(String sandboxId, String phase, String reason) {
    }
}
