package com.forge.channel.message;

import com.forge.channel.feishu.FeishuEventParser;
import java.time.OffsetDateTime;
import java.util.List;

/** 入站路由的纯函数：发送人过滤、群 @ 判定、@ 占位符清理与乱序判断。 */
public final class ChannelRoutingPolicy {

    private ChannelRoutingPolicy() {
    }

    public static boolean senderAllowed(String senderType) {
        return senderType == null || "user".equalsIgnoreCase(senderType);
    }

    public static boolean mentioned(String botOpenId, List<FeishuEventParser.Mention> mentions) {
        if (botOpenId == null || botOpenId.isBlank() || mentions == null || mentions.isEmpty()) {
            return false;
        }
        return mentions.stream().anyMatch(mention ->
                mention.openId() != null && mention.openId().equals(botOpenId));
    }

    public static String stripMentions(String text, List<FeishuEventParser.Mention> mentions) {
        String result = text == null ? "" : text;
        if (mentions != null) {
            for (FeishuEventParser.Mention mention : mentions) {
                if (mention.key() != null) {
                    result = result.replace(mention.key(), " ");
                }
            }
        }
        return result.replaceAll("\\s{2,}", " ").strip();
    }

    /** 飞书 create_time 早于会话最后一条时视为乱序；缺失时间戳（0）不判乱序。 */
    public static boolean outOfOrder(long createTime, OffsetDateTime lastMessageAt) {
        return createTime > 0 && lastMessageAt != null
                && createTime < lastMessageAt.toInstant().toEpochMilli();
    }
}
