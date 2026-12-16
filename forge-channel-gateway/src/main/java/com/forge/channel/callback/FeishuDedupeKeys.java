package com.forge.channel.callback;

import com.forge.channel.feishu.FeishuEventParser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 回调去重键：nonce 直接入键，卡片动作按操作人/消息/参数做 SHA-256，避免重复点击重复执行。 */
public final class FeishuDedupeKeys {

    private FeishuDedupeKeys() {
    }

    public static String nonce(String nonce) {
        return "nonce:" + nonce;
    }

    public static String action(FeishuEventParser.CardAction action) {
        String material = action.action() + "|" + action.openId() + "|" + action.messageId() + "|"
                + action.value() + "|" + action.formValue();
        return "action:" + sha256(material);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                builder.append(String.format("%02x", item));
            }
            return builder.toString();
        } catch (Exception ex) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
