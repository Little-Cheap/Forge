package com.forge.spi.notification;

import java.util.Map;

/** 通知 SPI：审批、告警、工单进展。P0 为站内信 + 飞书卡片。 */
public interface NotificationPort {

    void send(Notification notification);

    record Notification(String tenantId, String channel, String recipient, String template, Map<String, Object> params) {
    }
}
