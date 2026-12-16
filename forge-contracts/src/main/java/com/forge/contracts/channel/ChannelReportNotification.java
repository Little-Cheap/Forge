package com.forge.contracts.channel;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 运行时向渠道网关推送的定时报表通知（内部接口）。
 *
 * <p>只带报表标题、已经由 SQL 结果生成的摘要文本与接收人，不携带完整 CSV；
 * 完整数据在控制台按权限查看/导出，避免把大段业务数据写入渠道消息表。
 */
public record ChannelReportNotification(
        String eventKey,
        String title,
        String summary,
        List<ReportRecipient> recipients,
        OffsetDateTime occurredAt) {

    public ChannelReportNotification {
        recipients = recipients == null ? List.of() : List.copyOf(recipients);
    }

    /** type=user 按渠道身份映射 open_id；type=chat 直接使用群 ID。 */
    public record ReportRecipient(String type, String id) {
    }
}
