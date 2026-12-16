package com.forge.runtime.ask;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 答案反馈：负反馈必须给原因标签（不准确/不完整/过时/不相关）。 */
public record FeedbackRequest(
        @NotBlank(message = "rating 不能为空")
        @Pattern(regexp = "positive|negative", message = "rating 只能是 positive 或 negative")
        String rating,

        @Pattern(regexp = "inaccurate|incomplete|outdated|irrelevant",
                message = "reason 只能是 inaccurate/incomplete/outdated/irrelevant")
        String reason,

        @Size(max = 500, message = "补充说明不能超过 500 字")
        String comment) {
}
