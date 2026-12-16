package com.forge.runtime.ticket;

import jakarta.validation.constraints.Size;
import java.util.UUID;

/** 指派工单；assigneeId 为空表示退回队列（仅管理员）。 */
public record AssignTicketRequest(
        UUID assigneeId,
        @Size(max = 64, message = "处理组不能超过 64 字") String groupName,
        @Size(max = 500, message = "指派说明不能超过 500 字") String note) {
}
