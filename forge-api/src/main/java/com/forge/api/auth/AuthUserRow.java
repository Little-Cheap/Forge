package com.forge.api.auth;

import java.util.UUID;

/** 登录查询使用的用户行，包含密码哈希，禁止直接返回给客户端。 */
public record AuthUserRow(
        UUID id,
        String idpSubject,
        String email,
        String displayName,
        String passwordHash,
        String status) {
}
