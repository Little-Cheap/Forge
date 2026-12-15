package com.forge.spi.app;

import java.util.Map;

/**
 * 应用部署单元 SPI（P0 只冻结，P1 实现）。方法语义见 docs/architecture/07-app-platform.md 第 5 节。
 */
public interface AppRuntimeProvisioner {

    ProvisionResult provision(AppDeploymentSpec spec);

    void promote(String deploymentId, String targetEnvironment);

    void rollback(String deploymentId, String targetRevision);

    void destroy(String deploymentId);

    record AppDeploymentSpec(
            String deploymentId,
            String tenantId,
            String appVersionId,
            String environment,
            Map<String, Object> resources) {
    }

    record ProvisionResult(String deploymentId, String unitRef, String status, Map<String, Object> health) {
    }
}
