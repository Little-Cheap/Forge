package com.forge.contracts.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;

/**
 * 渠道身份自动匹配请求。三个字段至少一个非空；
 * 匹配优先级固定为工号 &gt; 企业邮箱 &gt; 手机号，避免同一人多条命中时结果不稳定。
 */
public record ResolveMemberRequest(
        @Size(max = 64, message = "工号不能超过 64 字") String employeeId,
        @Email(message = "邮箱格式不正确") @Size(max = 254, message = "邮箱不能超过 254 字") String email,
        @Size(max = 32, message = "手机号不能超过 32 字") String phone) {

    public boolean isEmpty() {
        return blank(employeeId) && blank(email) && blank(phone);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
