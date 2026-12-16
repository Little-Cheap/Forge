package com.forge.contracts.app;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 更新草稿版本。已发布/已废弃版本不可修改，服务端返回 409。 */
public record UpdateAppVersionRequest(
        @NotNull(message = "spec 不能为空")
        Map<String, Object> spec,

        @Size(max = 200, message = "变更说明不能超过 200 个字符")
        String changelog,

        List<AppTriggerView> triggers) {
}
