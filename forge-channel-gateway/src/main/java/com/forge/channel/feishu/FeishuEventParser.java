package com.forge.channel.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 飞书事件解析。只做字段提取与类型校验，不做业务判断；
 * 所有未知事件返回 empty type，由上层忽略并记录，不报错。
 */
@Component
public class FeishuEventParser {

    private final ObjectMapper objectMapper;

    public FeishuEventParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public JsonNode readTree(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "飞书回调报文不是合法 JSON");
        }
    }

    public UrlVerification urlVerification(JsonNode root) {
        JsonNode challenge = root.get("challenge");
        JsonNode token = root.get("token");
        if (challenge == null || challenge.asText().isBlank()) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "URL 校验缺少 challenge");
        }
        return new UrlVerification(challenge.asText(), token == null ? null : token.asText());
    }

    public Envelope envelope(JsonNode root) {
        JsonNode header = root.path("header");
        String eventId = text(header, "event_id");
        String eventType = text(header, "event_type");
        if (eventId == null || eventType == null) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "飞书事件缺少 event_id 或 event_type");
        }
        long createTime = longValue(header.get("create_time"));
        return new Envelope(eventId, eventType, createTime, text(header, "app_id"),
                text(header, "token"), root.path("event"));
    }

    public InboundMessage message(JsonNode event) {
        JsonNode message = event.path("message");
        String messageId = text(message, "message_id");
        String chatId = text(message, "chat_id");
        String chatType = text(message, "chat_type");
        if (messageId == null || chatId == null) {
            throw new ForgeException(ErrorCodes.CHANNEL_EVENT_INVALID, HttpStatus.BAD_REQUEST,
                    "飞书消息缺少 message_id 或 chat_id");
        }
        JsonNode sender = event.path("sender");
        JsonNode senderId = sender.path("sender_id");
        String senderType = text(sender, "sender_type");
        String messageType = text(message, "message_type");
        String text = extractText(messageType, text(message, "content"));
        List<Mention> mentions = new ArrayList<>();
        JsonNode mentionNodes = message.path("mentions");
        if (mentionNodes.isArray()) {
            for (JsonNode node : mentionNodes) {
                JsonNode id = node.path("id");
                mentions.add(new Mention(text(node, "key"), text(node, "name"),
                        text(id, "open_id"), text(id, "user_id"), text(id, "union_id"),
                        false));
            }
        }
        return new InboundMessage(messageId, chatId, "group".equalsIgnoreCase(chatType),
                text(senderId, "open_id"), text(senderId, "user_id"), text(senderId, "union_id"),
                senderType, messageType, text, mentions, longValue(message.get("create_time")), event);
    }

    public CardAction cardAction(Envelope envelope) {
        JsonNode event = envelope.event();
        JsonNode operator = event.path("operator");
        JsonNode action = event.path("action");
        JsonNode context = event.path("context");
        Map<String, Object> value = toMap(action.get("value"));
        Map<String, Object> formValue = toMap(action.get("form_value"));
        return new CardAction(text(operator, "open_id"), text(operator, "user_id"),
                text(operator, "union_id"), text(action, "tag"), value, formValue,
                text(context, "open_message_id"), text(context, "open_chat_id"),
                envelope.token());
    }

    public BotEvent botEvent(JsonNode event) {
        JsonNode operator = event.path("operator_id");
        return new BotEvent(text(event, "chat_id"), text(operator, "open_id"),
                text(operator, "user_id"), text(operator, "union_id"));
    }

    /** 纯文本直接取 text；富文本 post 降级拼接 title 与段落文字；其他类型留空。 */
    private String extractText(String messageType, String content) {
        if (content == null || content.isBlank() || messageType == null) {
            return "";
        }
        try {
            JsonNode node = objectMapper.readTree(content);
            if ("text".equals(messageType)) {
                return node.path("text").asText("").replace("\u00a0", " ");
            }
            if ("post".equals(messageType)) {
                StringBuilder builder = new StringBuilder();
                JsonNode title = node.get("title");
                if (title != null && !title.asText().isBlank()) {
                    builder.append(title.asText()).append('\n');
                }
                JsonNode contentNode = node.get("content");
                if (contentNode != null && contentNode.isArray()) {
                    for (JsonNode line : contentNode) {
                        if (line.isArray()) {
                            for (JsonNode element : line) {
                                if ("text".equals(element.path("tag").asText())) {
                                    builder.append(element.path("text").asText(""));
                                }
                            }
                            builder.append('\n');
                        }
                    }
                }
                return builder.toString().strip();
            }
        } catch (Exception ignored) {
            return "";
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            result.put(entry.getKey(), objectMapper.convertValue(entry.getValue(), Object.class));
        }
        return result;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static long longValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return 0L;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        try {
            return Long.parseLong(node.asText());
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    public record UrlVerification(String challenge, String token) {
    }

    public record Envelope(String eventId, String eventType, long createTime, String appId,
                           String token, JsonNode event) {
    }

    public record Mention(String key, String name, String openId, String userId, String unionId,
                          boolean isBot) {
    }

    public record InboundMessage(String messageId, String chatId, boolean group, String senderOpenId,
                                 String senderUserId, String senderUnionId, String senderType,
                                 String messageType, String text, List<Mention> mentions,
                                 long createTime, JsonNode raw) {
    }

    public record CardAction(String openId, String userId, String unionId, String tag,
                             Map<String, Object> value, Map<String, Object> formValue,
                             String messageId, String chatId, String token) {
        public String action() {
            Object action = value.get("action");
            return action == null ? "" : String.valueOf(action);
        }

        public String stringValue(String key) {
            Object value = this.value.get(key);
            return value == null ? null : String.valueOf(value);
        }

        public String formString(String key) {
            Object value = this.formValue.get(key);
            return value == null ? null : String.valueOf(value);
        }
    }

    public record BotEvent(String chatId, String operatorOpenId, String operatorUserId,
                           String operatorUnionId) {
    }
}
