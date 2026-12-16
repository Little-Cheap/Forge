package com.forge.contracts.app;

import java.util.List;

/** 应用详情：列表信息 + 全部版本、部署、路由、触发器与访问策略。 */
public record AppDetailView(
        AppView app,
        List<AppVersionView> versions,
        List<AppDeploymentView> deployments,
        List<AppRouteView> routes,
        List<AppTriggerView> triggers,
        AppAccessPolicyView accessPolicy) {
}
