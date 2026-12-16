package com.forge.runtime.report;

/** 定时报表接收人：user 走渠道身份映射，chat 直接按群 ID 发送。 */
public record ReportRecipient(String type, String id) {

    public boolean isUser() {
        return "user".equals(type);
    }

    public boolean isChat() {
        return "chat".equals(type);
    }
}
