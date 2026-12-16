package com.forge.contracts.app;

import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 创建新版本草稿；不传 spec 时克隆当前最新版本。 */
public record CreateAppVersionRequest(
        @Size(max = 200, message = "变更说明不能超过 200 个字符")
        String changelog,

        Map<String, Object> spec,

        List<AppTriggerView> triggers) {
}
