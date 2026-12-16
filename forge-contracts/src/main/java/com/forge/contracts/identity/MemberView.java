package com.forge.contracts.identity;

import java.util.UUID;

/** 租户内成员摘要，供运行时选择工单处理人；不含任何凭据或敏感字段。 */
public record MemberView(UUID id, String displayName, String email, String status) {
}
