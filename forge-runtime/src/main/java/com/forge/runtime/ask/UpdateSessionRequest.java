package com.forge.runtime.ask;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 会话改名。 */
public record UpdateSessionRequest(
        @NotBlank(message = "标题不能为空")
        @Size(max = 120, message = "标题不能超过 120 字")
        String title) {
}
