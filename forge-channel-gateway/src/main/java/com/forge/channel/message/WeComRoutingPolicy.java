package com.forge.channel.message;

import java.time.OffsetDateTime;
import java.util.regex.Pattern;

/**
 * 企业微信入站路由的纯函数：消息类型判定、群 @ 机器人、@ 前缀清理、转人工意图与乱序判断。
 * 保持无状态，便于单测覆盖边界。
 */
public final class WeComRoutingPolicy {

    private static final Pattern TRANSFER = Pattern.compile("^(转人工|人工客服|人工|找客服|客服)$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s{2,}");

    private WeComRoutingPolicy() {
    }

    public static boolean textSupported(String msgType) {
        return "text".equalsIgnoreCase(msgType);
    }

    public static boolean isEvent(String msgType) {
        return "event".equalsIgnoreCase(msgType);
    }

    /**
     * 群聊触发条件：正文包含 @机器人名称，或 MentionedList 中出现机器人名称。
     * 单聊不需要 @。
     */
    public static boolean mentioned(String botName, String content, String mentionedList) {
        if (botName == null || botName.isBlank()) {
            return false;
        }
        if (mentionedList != null && mentionedList.contains(botName)) {
            return true;
        }
        return content != null && content.contains("@" + botName);
    }

    /** 去掉 @机器人 前缀与多余空白，避免把 @ 当问题内容送给运行时。 */
    public static String stripMention(String content, String botName) {
        String result = content == null ? "" : content;
        if (botName != null && !botName.isBlank()) {
            result = result.replace("@" + botName, " ");
        }
        result = result.replaceAll("@[\\w\\u4e00-\\u9fa5\\-]{1,32}", " ");
        return WHITESPACE.matcher(result).replaceAll(" ").strip();
    }

    public static boolean transferRequest(String text) {
        return text != null && TRANSFER.matcher(text.strip()).matches();
    }

    /** 企业微信 CreateTime 为秒；早于会话最后一条视为乱序。缺失时间戳不判乱序。 */
    public static boolean outOfOrder(long createTimeSeconds, OffsetDateTime lastMessageAt) {
        return createTimeSeconds > 0 && lastMessageAt != null
                && createTimeSeconds * 1000L < lastMessageAt.toInstant().toEpochMilli();
    }
}
