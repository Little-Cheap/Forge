package com.forge.contracts.app;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.Map;

/** 应用定义中的触发器。Webhook 需要 key，schedule 需要 cron，channel 需要 ref。 */
public record AppTriggerView(
        @NotBlank(message = "触发器类型不能为空")
        @Pattern(regexp = "^(webhook|schedule|channel|event)$",
                message = "触发器类型只能是 webhook/schedule/channel/event")
        String type,

        @NotBlank(message = "触发器 key 不能为空")
        @Pattern(regexp = "^[a-z][a-z0-9-]{1,31}$", message = "触发器 key 需匹配 ^[a-z][a-z0-9-]{1,31}$")
        String key,

        Map<String, Object> config,

        Boolean enabled) {

    public boolean enabledOrDefault() {
        return enabled == null || enabled;
    }

    /** 触发器配置的安全副本，避免调用方修改原 Map；允许 JSON null 值。 */
    public Map<String, Object> configOrEmpty() {
        return config == null ? Map.of() : new java.util.LinkedHashMap<>(config);
    }

    public static AppTriggerView webhook(String key) {
        return new AppTriggerView("webhook", key, Map.of("auth", "hmac"), true);
    }

    public static AppTriggerView channel(String key, String ref) {
        return new AppTriggerView("channel", key, Map.of("ref", ref), true);
    }

    public static AppTriggerView schedule(String key, String cron, String timezone) {
        return new AppTriggerView("schedule", key,
                Map.of("cron", cron, "timezone", timezone == null ? "Asia/Shanghai" : timezone), true);
    }
}
