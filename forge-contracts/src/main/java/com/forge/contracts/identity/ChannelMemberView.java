package com.forge.contracts.identity;

import java.util.List;
import java.util.UUID;

/**
 * 渠道身份映射结果：由 forge-api 解析 cp.user，并附带平台角色。
 *
 * <p>只返回渠道网关建立会话与执行卡片动作所需的最小字段，不含手机号、工号等原始标识；
 * 角色来自 cp.role_binding，渠道网关据此转发 X-Forge-Roles，权限仍由运行时二次校验。
 */
public record ChannelMemberView(
        UUID id,
        String displayName,
        String email,
        String status,
        List<String> roles,
        String matchedBy) {
}
