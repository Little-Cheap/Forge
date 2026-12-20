package com.forge.common.auth;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;

/** 会话 Cookie 与 CSRF 双提交令牌的常量与解析工具。 */
public final class AuthCookies {

    public static final String SESSION_COOKIE = "forge_session";
    public static final String CSRF_COOKIE = "forge_csrf";
    public static final String CSRF_HEADER = "X-CSRF-Token";
    /** OIDC 授权请求与回调之间的浏览器绑定 Cookie，防止登录 CSRF。 */
    public static final String OIDC_STATE_COOKIE = "forge_oidc_state";

    private AuthCookies() {
    }

    public static Optional<String> findSession(HttpServletRequest request) {
        return find(request, SESSION_COOKIE);
    }

    public static Optional<String> findCsrf(HttpServletRequest request) {
        return find(request, CSRF_COOKIE);
    }

    public static Optional<String> findOidcState(HttpServletRequest request) {
        return find(request, OIDC_STATE_COOKIE);
    }

    private static Optional<String> find(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName()) && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    /** 双提交校验：Header 必须与 Cookie 完全一致，使用常量时间比较避免时序侧信道。 */
    public static boolean csrfMatches(String cookieToken, String headerToken) {
        if (cookieToken == null || headerToken == null) {
            return false;
        }
        return MessageDigest.isEqual(cookieToken.getBytes(StandardCharsets.UTF_8),
                headerToken.getBytes(StandardCharsets.UTF_8));
    }

    /** 安全方法不要求 CSRF；GET/HEAD/OPTIONS/TRACE 均为只读语义。 */
    public static boolean requiresCsrf(String method) {
        if (method == null) {
            return true;
        }
        return switch (method.toUpperCase()) {
            case "GET", "HEAD", "OPTIONS", "TRACE" -> false;
            default -> true;
        };
    }

    public static String setCookie(String name, String value, int maxAgeSeconds, boolean httpOnly,
                                   boolean secure) {
        StringBuilder builder = new StringBuilder()
                .append(name).append('=').append(value)
                .append("; Path=/")
                .append("; Max-Age=").append(maxAgeSeconds)
                .append("; SameSite=Lax");
        if (httpOnly) {
            builder.append("; HttpOnly");
        }
        if (secure) {
            builder.append("; Secure");
        }
        return builder.toString();
    }

    public static String clearCookie(String name, boolean secure) {
        return setCookie(name, "", 0, true, secure);
    }
}
