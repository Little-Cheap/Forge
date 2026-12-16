package com.forge.channel.feishu;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 飞书事件订阅加解密与签名算法。
 *
 * <ul>
 *   <li>加密：AES-256-CBC，key = SHA-256(Encrypt Key)，IV 为 Base64 解码后前 16 字节，PKCS#7 填充。</li>
 *   <li>签名：SHA-256(timestamp + nonce + Encrypt Key + rawBody) 的十六进制。</li>
 * </ul>
 */
public final class FeishuCrypto {

    private FeishuCrypto() {
    }

    public static String decrypt(String encrypted, String encryptKey) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(encryptKey.getBytes(StandardCharsets.UTF_8));
            byte[] payload = Base64.getDecoder().decode(encrypted);
            if (payload.length <= 16) {
                throw new IllegalArgumentException("密文长度不足");
            }
            byte[] iv = new byte[16];
            System.arraycopy(payload, 0, iv, 0, 16);
            byte[] ciphertext = new byte[payload.length - 16];
            System.arraycopy(payload, 16, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new FeishuProtocolException("飞书事件解密失败", ex);
        }
    }

    /** 生成测试与本地模拟用的密文。生产解密路径与该方法使用同一套算法。 */
    public static String encrypt(String plaintext, String encryptKey) {
        try {
            byte[] key = MessageDigest.getInstance("SHA-256")
                    .digest(encryptKey.getBytes(StandardCharsets.UTF_8));
            byte[] iv = new byte[16];
            new java.security.SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[16 + ciphertext.length];
            System.arraycopy(iv, 0, payload, 0, 16);
            System.arraycopy(ciphertext, 0, payload, 16, ciphertext.length);
            return Base64.getEncoder().encodeToString(payload);
        } catch (Exception ex) {
            throw new FeishuProtocolException("飞书事件加密失败", ex);
        }
    }

    public static String signature(String timestamp, String nonce, String encryptKey, String rawBody) {
        try {
            String material = timestamp + nonce + encryptKey + rawBody;
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return toHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    public static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x", value));
        }
        return builder.toString();
    }

    /** 协议解析/解密失败，由调用方映射为 400，不返回内部细节。 */
    public static class FeishuProtocolException extends RuntimeException {
        public FeishuProtocolException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
