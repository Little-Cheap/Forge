package com.forge.common.auth;

/** 认证过滤器共用的路径判定：只有明确公开的路径才允许匿名访问。 */
public final class AuthPaths {

    private AuthPaths() {
    }

    /** 控制面公开路径：登录、OIDC 回调、健康检查与错误页。 */
    public static boolean isPublic(String path) {
        if (path == null) {
            return false;
        }
        return path.startsWith("/actuator")
                || path.equals("/error")
                || path.equals("/api/v1/auth/config")
                || path.equals("/api/v1/auth/local/login")
                || path.startsWith("/api/v1/auth/oidc/")
                // 工作流 Webhook 由 HMAC 签名鉴权，不使用控制台会话。
                || path.startsWith("/api/v1/webhooks/");
    }

    /** 需要会话鉴权的用户接口路径。 */
    public static boolean isProtectedApi(String path) {
        return path != null && (path.startsWith("/api/") || path.startsWith("/apps/"));
    }

    /** 渠道回调与健康检查由渠道自身验签，不要求控制台会话。 */
    public static boolean isChannelCallback(String path) {
        return path != null && (path.startsWith("/channels/") || path.equals("/channels"));
    }
}
