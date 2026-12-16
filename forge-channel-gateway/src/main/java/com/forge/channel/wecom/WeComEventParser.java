package com.forge.channel.wecom;

import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 企业微信回调解析。只做字段提取与类型校验，不做业务判断。
 *
 * <p>兼容两类报文：应用消息回调（MsgId/MsgType/Content 平铺字段）与
 * 群机器人回调（ChatId/ChatType、MentionedList、Text 嵌套节点）。
 */
@Component
public class WeComEventParser {

    public Outer outer(String rawXml) {
        Map<String, String> values = WeComXml.parse(rawXml);
        String encrypted = trim(values.get("Encrypt"));
        if (encrypted == null) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "企业微信回调缺少 Encrypt 节点");
        }
        return new Outer(trim(values.get("ToUserName")), encrypted, trim(values.get("AgentID")));
    }

    public Inbound inbound(String decryptedXml) {
        Map<String, String> values = WeComXml.parse(decryptedXml);
        String fromUser = firstNonBlank(values.get("FromUserName"), values.get("From"));
        String msgType = trim(values.get("MsgType"));
        if (fromUser == null || msgType == null) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "企业微信消息缺少 FromUserName 或 MsgType");
        }
        String chatId = trim(values.get("ChatId"));
        // 只有拿到 ChatId 才按群会话处理：应用单聊回调没有 ChatId，
        // 仅凭 ChatType 群标记但没有 ChatId 时按单聊兜底，避免空会话 ID 落库失败。
        boolean group = chatId != null;
        String content = firstNonBlank(values.get("Content"), values.get("Text"));
        return new Inbound(
                firstNonBlank(values.get("ToUserName"), ""),
                fromUser,
                parseLong(values.get("CreateTime")),
                msgType.toLowerCase(),
                content == null ? "" : content,
                trim(values.get("MsgId")),
                trim(values.get("Event")),
                trim(values.get("EventKey")),
                trim(values.get("MediaId")),
                chatId,
                group,
                trim(values.get("MentionedList")));
    }

    /** 判断是否为事件（subscribe / enter_agent 等），事件不进入问答。 */
    public boolean isEvent(Inbound inbound) {
        return "event".equals(inbound.msgType());
    }

    /** 幂等键：消息用 MsgId，事件用 事件名+发送人+时间戳；缺失时退化为类型+时间。 */
    public String dedupeKey(Inbound inbound) {
        if (inbound.msgId() != null && !inbound.msgId().isBlank()) {
            return truncate("msg:" + inbound.msgId());
        }
        if (inbound.event() != null && !inbound.event().isBlank()) {
            return truncate("event:" + inbound.event() + ":" + inbound.fromUser()
                    + ":" + inbound.createTime() + ":" + String.valueOf(inbound.eventKeyName()));
        }
        return truncate("raw:" + inbound.fromUser() + ":" + inbound.createTime() + ":"
                + inbound.msgType());
    }

    private static String trim(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.strip();
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second != null && !second.isBlank() ? second : null;
    }

    private static long parseLong(String value) {
        try {
            return value == null ? 0L : Long.parseLong(value.strip());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private static String truncate(String value) {
        return value.length() > 200 ? value.substring(0, 200) : value;
    }

    public record Outer(String toUserName, String encrypted, String agentId) {
    }

    public record Inbound(String toUserName, String fromUser, long createTime, String msgType,
                          String content, String msgId, String event, String eventKeyName,
                          String mediaId, String chatId, boolean group, String mentionedList) {
    }
}
