package com.forge.api.member;

import java.util.UUID;

/** cp."user" 的渠道匹配投影，包含匹配所需的原始字段，仅在服务端内部使用。 */
public record MemberIdentityRow(
        UUID id,
        String displayName,
        String email,
        String phone,
        String employeeId,
        String status) {
}
