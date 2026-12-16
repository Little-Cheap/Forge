package com.forge.contracts.app;

import java.util.List;
import java.util.Map;

/** 版本预览：服务端渲染的独立 HTML，可直接放入 iframe srcDoc；未发布版本也可预览。 */
public record AppPreviewView(
        String appKey,
        String appName,
        int version,
        String status,
        Map<String, Object> spec,
        String html,
        List<AppValidationView.Issue> warnings) {
}
