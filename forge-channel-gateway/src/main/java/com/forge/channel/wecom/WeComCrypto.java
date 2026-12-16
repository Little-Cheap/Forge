package com.forge.channel.wecom;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 企业微信回调加解密与签名算法（与飞书的 AES-GCM 完全不同，不能复用）。
 *
 * <ul>
 *   <li>签名：SHA1(sort(token, timestamp, nonce, encrypt) 拼接)，与企微文档一致。</li>
 *   <li>加密：AES-256-CBC，key = Base64Decode(EncodingAESKey + "=")，IV 取 key 前 16 字节。</li>
 *   <li>明文结构：random(16) + msg_len(4, 网络字节序) + msg + receiveid。</li>
 *   <li>填充：PKCS#7 但块大小为 32 字节，因此使用 NoPadding 手工补位。</li>
 * </ul>
 */
public final class WeComCrypto {

    private static final int BLOCK_SIZE = 32;
    private static final int RANDOM_LENGTH = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WeComCrypto() {
    }

    public static String signature(String token, String timestamp, String nonce, String encrypt) {
        String[] parts = {nullToEmpty(token), nullToEmpty(timestamp), nullToEmpty(nonce),
                nullToEmpty(encrypt)};
        Arrays.sort(parts);
        String material = String.join("", parts);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return toHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-1 不可用", ex);
        }
    }

    /** 解密回调报文，并校验 receiveid（企业微信要求与 corpid 一致）。 */
    public static String decrypt(String encrypted, String encodingAesKey, String receiveId) {
        try {
            byte[] key = aesKey(encodingAesKey);
            byte[] payload = Base64.getDecoder().decode(encrypted);
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOf(key, 16)));
            byte[] plain = cipher.doFinal(payload);
            byte[] unpadded = unpad(plain);
            if (unpadded.length < RANDOM_LENGTH + 4) {
                throw new IllegalArgumentException("明文长度不足");
            }
            int msgLength = ((unpadded[RANDOM_LENGTH] & 0xFF) << 24)
                    | ((unpadded[RANDOM_LENGTH + 1] & 0xFF) << 16)
                    | ((unpadded[RANDOM_LENGTH + 2] & 0xFF) << 8)
                    | (unpadded[RANDOM_LENGTH + 3] & 0xFF);
            int from = RANDOM_LENGTH + 4;
            int to = from + msgLength;
            if (msgLength < 0 || to > unpadded.length) {
                throw new IllegalArgumentException("明文长度字段非法");
            }
            String message = new String(unpadded, from, msgLength, StandardCharsets.UTF_8);
            String actualReceiveId = new String(unpadded, to, unpadded.length - to,
                    StandardCharsets.UTF_8);
            if (receiveId != null && !receiveId.isBlank()
                    && !MessageDigest.isEqual(receiveId.getBytes(StandardCharsets.UTF_8),
                    actualReceiveId.getBytes(StandardCharsets.UTF_8))) {
                throw new WeComReceiveIdMismatchException();
            }
            return message;
        } catch (WeComReceiveIdMismatchException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WeComProtocolException("企业微信回调解密失败", ex);
        }
    }

    /** 生成测试与本地模拟用的密文；生产解密路径与该方法使用同一套算法。 */
    public static String encrypt(String plaintext, String encodingAesKey, String receiveId) {
        try {
            byte[] key = aesKey(encodingAesKey);
            byte[] message = plaintext.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            byte[] random = new byte[RANDOM_LENGTH];
            RANDOM.nextBytes(random);
            payload.write(random);
            payload.write(new byte[]{(byte) (message.length >>> 24), (byte) (message.length >>> 16),
                    (byte) (message.length >>> 8), (byte) message.length});
            payload.write(message);
            if (receiveId != null && !receiveId.isBlank()) {
                payload.write(receiveId.getBytes(StandardCharsets.UTF_8));
            }
            byte[] padded = pad(payload.toByteArray());
            Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new IvParameterSpec(Arrays.copyOf(key, 16)));
            return Base64.getEncoder().encodeToString(cipher.doFinal(padded));
        } catch (Exception ex) {
            throw new WeComProtocolException("企业微信回调加密失败", ex);
        }
    }

    /** 校验 EncodingAESKey 是否为 43 位 Base64 字符。 */
    public static boolean validEncodingAesKey(String value) {
        if (value == null || value.length() != 43) {
            return false;
        }
        for (int index = 0; index < value.length(); index += 1) {
            char ch = value.charAt(index);
            boolean allowed = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '+' || ch == '/';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    public static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(left.toLowerCase().getBytes(StandardCharsets.UTF_8),
                right.toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] aesKey(String encodingAesKey) {
        if (!validEncodingAesKey(encodingAesKey)) {
            throw new IllegalArgumentException("EncodingAESKey 必须是 43 位 Base64 字符");
        }
        byte[] key = Base64.getDecoder().decode(encodingAesKey + "=");
        if (key.length != 32) {
            throw new IllegalArgumentException("EncodingAESKey 解码后必须是 32 字节");
        }
        return key;
    }

    private static byte[] pad(byte[] data) {
        int padLength = BLOCK_SIZE - (data.length % BLOCK_SIZE);
        byte[] result = Arrays.copyOf(data, data.length + padLength);
        Arrays.fill(result, data.length, result.length, (byte) padLength);
        return result;
    }

    private static byte[] unpad(byte[] data) {
        if (data.length == 0 || data.length % BLOCK_SIZE != 0) {
            throw new IllegalArgumentException("密文长度非法");
        }
        int padLength = data[data.length - 1] & 0xFF;
        if (padLength < 1 || padLength > BLOCK_SIZE || padLength > data.length) {
            throw new IllegalArgumentException("填充长度非法");
        }
        for (int index = data.length - padLength; index < data.length; index += 1) {
            if ((data[index] & 0xFF) != padLength) {
                throw new IllegalArgumentException("填充内容非法");
            }
        }
        return Arrays.copyOf(data, data.length - padLength);
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format("%02x", value));
        }
        return builder.toString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 协议解析/解密失败，由调用方映射为 400，不返回内部细节。 */
    public static class WeComProtocolException extends RuntimeException {
        public WeComProtocolException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** receiveid 与配置的 corpid 不一致：视为伪造回调，直接拒绝。 */
    public static class WeComReceiveIdMismatchException extends RuntimeException {
        public WeComReceiveIdMismatchException() {
            super("企业微信回调 receiveid 校验失败");
        }
    }
}
