package com.forge.runtime.ticket;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 状态流转。目标状态必须是状态机允许的值，具体校验在 TicketWorkflow。 */
public record TransitionTicketRequest(
        @NotBlank(message = "目标状态不能为空")
        @Pattern(regexp = "pending|in_progress|pending_approval|pending_confirm|resolved|closed|transferred",
                message = "目标状态不合法")
        String status,
        @Size(max = 1000, message = "流转说明不能超过 1000 字")
        String note) {
}
