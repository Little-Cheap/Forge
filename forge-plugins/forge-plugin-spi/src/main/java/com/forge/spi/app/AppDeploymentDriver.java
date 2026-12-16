package com.forge.spi.app;

import java.util.Map;

/**
 * 应用部署驱动 SPI。控制面负责应用模型、版本与路由，驱动只负责把不可变产物落到具体运行环境。
 *
 * <p>实现必须如实返回结果：健康检查未通过时返回 failed，不能把「清单已生成」当成部署成功。
 * 当前提供两个驱动：
 * <ul>
 *   <li>{@code local}：写静态产物并托管真实进程（开发/联调）；</li>
 *   <li>{@code k8s}：生成 Deployment/Service/Ingress/ConfigMap/Secret 清单，不直接访问集群。</li>
 * </ul>
 */
public interface AppDeploymentDriver {

    /** 驱动标识，写入 cp.app_deployment.driver，例如 local / k8s。 */
    String name();

    /** 该驱动是否接管给定环境（dev/staging/prod）。 */
    boolean supports(String environment);

    /** 部署不可变产物；失败时返回 status=failed 并携带原因，不抛异常中断审计。 */
    DeployResult deploy(DeployRequest request);

    /** 回滚到已存在的单元：复用原产物与端口，只做进程恢复与健康检查。 */
    DeployResult rollback(UnitState state);

    /** 销毁单元；失败不抛出，记录在返回值日志中即可。 */
    void destroy(UnitState state);

    /** 健康检查：进程/HTTP/页面标记，或集群下发状态。 */
    HealthResult health(UnitState state);

    record DeployRequest(
            String deploymentId,
            String tenantId,
            String tenantCode,
            String appKey,
            String appName,
            int version,
            String environment,
            Map<String, Object> spec,
            Map<String, byte[]> files,
            Map<String, Object> options) {
    }

    record DeployResult(
            String status,
            String unitRef,
            String accessUrl,
            Map<String, Object> health,
            Map<String, Object> runtime,
            String failureReason) {

        public static DeployResult active(String unitRef, String accessUrl,
                                          Map<String, Object> health, Map<String, Object> runtime) {
            return new DeployResult("active", unitRef, accessUrl, health, runtime, null);
        }

        public static DeployResult rendered(String unitRef, String accessUrl,
                                            Map<String, Object> health, Map<String, Object> runtime) {
            return new DeployResult("rendered", unitRef, accessUrl, health, runtime, null);
        }

        public static DeployResult failed(String unitRef, String failureReason,
                                          Map<String, Object> health, Map<String, Object> runtime) {
            return new DeployResult("failed", unitRef, null, health, runtime, failureReason);
        }
    }

    record UnitState(String unitRef, Map<String, Object> runtime) {
    }

    record HealthResult(boolean healthy, Map<String, Object> detail) {
    }
}
