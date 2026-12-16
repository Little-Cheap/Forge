package com.forge.runtime.ticket;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * 渠道转工单（内部接口）。来源固定为飞书单聊/群聊，租户、提交人与角色由已校验的内部调用头提供，
 * 群 ID、消息 ID 与消息链接写入工单上下文，处理仍在工单工作台完成。
 */
public record ChannelTicketRequest(
        @NotNull(message = "提交人不能为空") UUID userId,
        @NotBlank(message = "来源不能为空")
        @Pattern(regexp = "feishu_dm|feishu_group", message = "渠道来源只能是 feishu_dm 或 feishu_group")
        String source,
        @Size(max = 200, message = "标题不能超过 200 字") String title,
        @Size(max = 5000, message = "补充说明不能超过 5000 字") String description,
        @Pattern(regexp = "consult|incident|complaint|request|other", message = "工单类型不合法")
        String type,
        @Pattern(regexp = "P0|P1|P2|P3", message = "优先级只能是 P0/P1/P2/P3")
        String priority,
        String sessionId,
        @Size(max = 128, message = "群 ID 不能超过 128 字") String chatId,
        @Size(max = 200, message = "群名称不能超过 200 字") String chatName,
        @Size(max = 128, message = "消息 ID 不能超过 128 字") String messageId,
        @Size(max = 500, message = "消息链接不能超过 500 字") String messageLink) {
}
