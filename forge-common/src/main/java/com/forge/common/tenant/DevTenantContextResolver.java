package com.forge.common.tenant;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.web.RequestContextHolder;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 开发期的租户上下文解析器：从请求头读取租户/用户，缺省落到本地 demo 租户。
 *
 * <p>这是 OIDC 接入（M1）前的临时方案，仅允许在 forge.auth.mode=dev 且 local 环境使用，
 * 生产必须切换为 JWT 解析。
 */
public class DevTenantContextResolver {

    public static final String TENANT_HEADER = "X-Forge-Tenant";
    public static final String USER_HEADER = "X-Forge-User";
    public static final String ROLES_HEADER = "X-Forge-Roles";
    public static final String SESSION_HEADER = "X-Forge-Session";

    private final ForgeProperties properties;

    public DevTenantContextResolver(ForgeProperties properties) {
        this.properties = properties;
    }

    public TenantContext resolve(String tenantHeader, String userHeader, String rolesHeader, String sessionHeader) {
        UUID tenantId = parseUuid(TENANT_HEADER, tenantHeader, properties.tenancy().defaultTenantId());
        UUID userId = parseUuid(USER_HEADER, userHeader, properties.tenancy().defaultUserId());
        Set<String> roles = parseRoles(rolesHeader);
        return new TenantContext(tenantId, userId, sessionHeader, roles, Set.of(),
                IsolationLevel.L0, RequestContextHolder.traceId());
    }

    private Set<String> parseRoles(String header) {
        if (header == null || header.isBlank()) {
            return new LinkedHashSet<>(properties.tenancy().defaultRoles());
        }
        return Arrays.stream(header.split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private UUID parseUuid(String headerName, String value, UUID fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "请求头 " + headerName + " 必须是合法 UUID");
        }
    }
}
