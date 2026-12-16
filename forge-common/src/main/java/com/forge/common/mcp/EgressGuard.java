package com.forge.common.mcp;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Set;

/**
 * MCP 出网白名单与地址校验。
 *
 * <p>规则：endpoint 必须是声明过的 host；生产禁止 http、回环、私网、链路本地与云元数据地址；
 * 本地开发只有在显式 allowLocal 且 host 被连接器白名单声明时才允许 127.0.0.1/localhost。
 */
public final class EgressGuard {

    private static final Set<String> METADATA_HOSTS = Set.of(
            "169.254.169.254", "100.100.100.200", "metadata.google.internal");

    private EgressGuard() {
    }

    public record Decision(boolean allowed, String reason, String resolvedHost) {
        public static Decision allow(String host) {
            return new Decision(true, null, host);
        }

        public static Decision deny(String reason) {
            return new Decision(false, reason, null);
        }
    }

    public static Decision validate(String endpoint, List<String> allowedHosts, boolean allowLocal) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (RuntimeException ex) {
            return Decision.deny("endpoint 不是合法 URL");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return Decision.deny("endpoint 缺少 host");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost().toLowerCase();
        if (!"https".equals(scheme) && !("http".equals(scheme) && allowLocal)) {
            return Decision.deny("生产仅允许 HTTPS，当前协议：" + scheme);
        }
        if (METADATA_HOSTS.contains(host)) {
            return Decision.deny("禁止访问云元数据地址");
        }
        boolean declared = allowedHosts != null && allowedHosts.stream()
                .map(value -> value == null ? "" : value.trim().toLowerCase())
                .anyMatch(pattern -> hostMatches(pattern, host));
        if (!declared) {
            return Decision.deny("host 不在连接器出网白名单：" + host);
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return Decision.deny("无法解析 host：" + host);
            }
            for (InetAddress address : addresses) {
                if (address.isLinkLocalAddress() || address.isMulticastAddress()
                        || address.isAnyLocalAddress()) {
                    return Decision.deny("禁止访问链路本地/组播地址");
                }
                if (!allowLocal && (address.isLoopbackAddress() || address.isSiteLocalAddress())) {
                    return Decision.deny("生产禁止访问回环或私网地址");
                }
                if (allowLocal && address.isLoopbackAddress()
                        && !("127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host))) {
                    return Decision.deny("回环地址需显式使用 127.0.0.1/localhost 并加入白名单");
                }
            }
            return Decision.allow(host);
        } catch (Exception ex) {
            return Decision.deny("域名解析失败：" + ex.getMessage());
        }
    }

    private static boolean hostMatches(String pattern, String host) {
        if (pattern == null || pattern.isBlank()) {
            return false;
        }
        if ("*".equals(pattern)) {
            return true;
        }
        if (pattern.startsWith("*.")) {
            return host.endsWith(pattern.substring(1));
        }
        return pattern.equals(host);
    }
}
