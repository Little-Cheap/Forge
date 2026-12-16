package com.forge.contracts.app;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 创建应用（向导模板驱动）。服务端用 templateKey 生成第一版草稿 spec，
 * agentRef / knowledgeBaseRef / pageType 允许覆盖模板默认值。
 */
public record CreateAppRequest(
        @NotBlank(message = "应用 key 不能为空")
        @Pattern(regexp = "^[a-z][a-z0-9-]{2,31}$", message = "应用 key 需匹配 ^[a-z][a-z0-9-]{2,31}$")
        String key,

        @NotBlank(message = "应用名称不能为空")
        @Size(max = 80, message = "应用名称不能超过 80 个字符")
        String name,

        @Size(max = 500, message = "应用描述不能超过 500 个字符")
        String description,

        @NotBlank(message = "必须选择创建模板")
        String templateKey,

        String agentRef,

        String knowledgeBaseRef,

        @Pattern(regexp = "^(chat|form|ticket)$", message = "页面类型只能是 chat/form/ticket")
        String pageType,

        @Pattern(regexp = "^(private|roles|tenant)$", message = "可见范围只能是 private/roles/tenant")
        String visibility,

        List<String> roles,

        Boolean allowAnonymous,

        List<AppTriggerView> triggers,

        String changelog) {
}
