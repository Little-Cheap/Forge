package com.forge.common.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Cookie 属性与 CSRF 双提交校验。 */
class AuthCookiesTest {

    @Test
    void csrfRequiresMatchingCookieAndHeader() {
        assertThat(AuthCookies.csrfMatches("token-1", "token-1")).isTrue();
        assertThat(AuthCookies.csrfMatches("token-1", "token-2")).isFalse();
        assertThat(AuthCookies.csrfMatches(null, "token-1")).isFalse();
        assertThat(AuthCookies.csrfMatches("token-1", null)).isFalse();
        assertThat(AuthCookies.csrfMatches("", "")).isTrue();
    }

    @Test
    void safeMethodsDoNotRequireCsrf() {
        assertThat(AuthCookies.requiresCsrf("GET")).isFalse();
        assertThat(AuthCookies.requiresCsrf("HEAD")).isFalse();
        assertThat(AuthCookies.requiresCsrf("OPTIONS")).isFalse();
        assertThat(AuthCookies.requiresCsrf("POST")).isTrue();
        assertThat(AuthCookies.requiresCsrf("PUT")).isTrue();
        assertThat(AuthCookies.requiresCsrf("PATCH")).isTrue();
        assertThat(AuthCookies.requiresCsrf("DELETE")).isTrue();
    }

    @Test
    void sessionCookieIsHttpOnlySameSiteLaxAndSecureWhenRequired() {
        String local = AuthCookies.setCookie(AuthCookies.SESSION_COOKIE, "v", 600, true, false);
        assertThat(local)
                .startsWith("forge_session=v; Path=/; Max-Age=600; SameSite=Lax")
                .contains("HttpOnly")
                .doesNotContain("Secure");

        String prod = AuthCookies.setCookie(AuthCookies.SESSION_COOKIE, "v", 600, true, true);
        assertThat(prod).contains("HttpOnly").contains("Secure").contains("SameSite=Lax");

        String csrf = AuthCookies.setCookie(AuthCookies.CSRF_COOKIE, "c", 600, false, true);
        assertThat(csrf).doesNotContain("HttpOnly").contains("Secure");
    }
}
