package com.forge.channel.feishu;

import com.forge.channel.app.ChannelAppConfig;
import java.util.Map;

/**
 * 飞书开放 API 的最小封装：租户令牌、通讯录用户、机器人信息、发消息、群信息。
 * 真实实现走 HTTPS；测试用本地 HTTP 模拟服务，不 mock 方法级调用。
 */
public interface FeishuApiClient {

    String tenantAccessToken(ChannelAppConfig app);

    FeishuUserProfile userProfile(ChannelAppConfig app, String openId);

    String botOpenId(ChannelAppConfig app);

    String sendText(ChannelAppConfig app, String receiveId, String receiveIdType, String text);

    String sendCard(ChannelAppConfig app, String receiveId, String receiveIdType, Map<String, Object> card);

    String chatName(ChannelAppConfig app, String chatId);

    record FeishuUserProfile(String openId, String userId, String unionId, String name,
                             String email, String mobile, String employeeNo) {
    }

    /** 飞书 API 失败：只保留错误码与可读信息，不打印令牌和请求体。 */
    class FeishuApiException extends RuntimeException {
        private final int code;

        public FeishuApiException(int code, String message) {
            super(message);
            this.code = code;
        }

        public int code() {
            return code;
        }
    }
}
