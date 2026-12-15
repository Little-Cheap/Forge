package com.forge.spi.channel;

import java.util.Map;

/**
 * 渠道协议适配 SPI。Forge 自研统一消息模型与身份/会话映射，协议细节由此接口隔离。
 */
public interface ChannelAdapter {

    String channelType();

    /** 验签 + 解密，失败必须抛异常，不得进入业务。 */
    Map<String, Object> verifyAndDecrypt(Map<String, String> headers, String rawBody);

    /** 解析为统一入站消息。 */
    InboundMessage normalize(Map<String, Object> payload);

    /** 下发消息，返回渠道侧消息 ID。 */
    String send(OutboundMessage message);

    record InboundMessage(
            String externalMessageId,
            String externalConversationId,
            String externalUserId,
            String text,
            long timestamp,
            boolean groupChat,
            Map<String, Object> raw) {
    }

    record OutboundMessage(
            String externalConversationId,
            String replyTo,
            String content,
            Map<String, Object> options) {
    }
}
