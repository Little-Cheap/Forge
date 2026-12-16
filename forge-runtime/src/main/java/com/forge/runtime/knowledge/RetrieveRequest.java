package com.forge.runtime.knowledge;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 检索调试请求。 */
public record RetrieveRequest(
        @NotBlank(message = "检索问题不能为空")
        @Size(max = 1000, message = "检索问题不能超过 1000 字")
        String query,

        @Min(1)
        @Max(50)
        Integer topK,

        String kbId) {
}
