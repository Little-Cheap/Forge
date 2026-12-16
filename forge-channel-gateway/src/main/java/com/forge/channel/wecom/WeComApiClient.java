package com.forge.channel.wecom;

import com.forge.channel.app.WeComAppConfig;
import java.util.Map;

/**
 * 企业微信服务端 API 的最小封装：access_token、通讯录用户、应用信息与三类出站消息。
 * 真实实现走 HTTPS；测试用本地 HTTP 模拟服务，不 mock 方法级调用。
 */
public interface WeComApiClient {

    String TO_USER = "touser";
    String CHAT_ID = "chatid";

    String accessToken(WeComAppConfig app);

    WeComUser userProfile(WeComAppConfig app, String userId);

    String agentName(WeComAppConfig app);

    String sendText(WeComAppConfig app, String receiveIdType, String receiveId, String text);

    String sendMarkdown(WeComAppConfig app, String receiveIdType, String receiveId, String markdown);

    String sendTemplateCard(WeComAppConfig app, String receiveIdType, String receiveId,
                            Map<String, Object> card);

    /**
     * 通讯录用户摘要。status 语义沿用企业微信：1 已激活、2 已禁用、4 未激活、5 已退出企业。
     * alias 常被企业用作工号，因此参与工号匹配。
     */
    record WeComUser(String userId, String name, String alias, String email, String mobile,
                     int status) {

        public boolean left() {
            return status == 5;
        }

        public boolean disabled() {
            return status == 2 || status == 4;
        }

        public boolean active() {
            return status == 1 || status == 0;
        }
    }

    /** 企业微信 API 失败：只保留错误码与可读信息，不打印 token 和请求体。 */
    class WeComApiException extends RuntimeException {
        private final int code;

        public WeComApiException(int code, String message) {
            super(message);
            this.code = code;
        }

        public int code() {
            return code;
        }
    }
}
