package com.forge.api.app;

import com.forge.common.error.ForgeException;
import com.forge.spi.app.AppRuntimeProvisioner;
import org.springframework.stereotype.Component;

/** P0 空实现：应用部署单元创建在 P1 才提供，任何调用都明确失败。 */
@Component
public class NoopAppRuntimeProvisioner implements AppRuntimeProvisioner {

    static final String MESSAGE = "应用构建与部署将在 P1 提供";

    @Override
    public ProvisionResult provision(AppDeploymentSpec spec) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @Override
    public void promote(String deploymentId, String targetEnvironment) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @Override
    public void rollback(String deploymentId, String targetRevision) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }

    @Override
    public void destroy(String deploymentId) {
        throw ForgeException.featureNotEnabled(MESSAGE);
    }
}
