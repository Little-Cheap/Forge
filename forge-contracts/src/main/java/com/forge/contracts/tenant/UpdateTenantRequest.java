package com.forge.contracts.tenant;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 租户信息更新。P0 只允许改名与启停；删除走软删且需要平台管理员（M1）。
 */
public record UpdateTenantRequest(
        @Size(min = 1, max = 128, message = "租户名称长度需在 1-128 之间")
        String name,

        @Pattern(regexp = "active|suspended", message = "状态只能是 active 或 suspended")
        String status) {
}
