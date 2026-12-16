package com.forge.contracts.app;

import java.util.List;
import java.util.Map;

/** 创建向导模板：默认页面、权限、触发器与可配置字段。 */
public record AppTemplateView(
        String key,
        String name,
        String description,
        String pageType,
        List<String> capabilities,
        List<AppTriggerView> defaultTriggers,
        Map<String, Object> defaultSpec) {
}
