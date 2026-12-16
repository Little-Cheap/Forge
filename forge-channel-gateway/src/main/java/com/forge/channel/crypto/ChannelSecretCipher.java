package com.forge.channel.crypto;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 渠道密钥加密存储：AES-256-GCM，随机 12 字节 IV，密文格式为
 * {@code version(1) || iv(12) || ciphertext+tag}。密钥由 FORGE_CHANNEL_ENCRYPTION_KEY 派生。
 *
 * <p>只用于数据库落地；控制台读取时只返回掩码，不返回明文。
 */
@Component
public class ChannelSecretCipher {

    private static final byte VERSION = 1;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom random = new SecureRandom();
    private final byte[] key;

    public ChannelSecretCipher(ChannelProperties properties,
                               @org.springframework.beans.factory.annotation.Value("${forge.env:local}") String env) {
        String material = properties.encryptionKey();
        boolean local = "local".equalsIgnoreCase(env) || "test".equalsIgnoreCase(env);
        boolean defaultKey = material != null && material.startsWith("local-dev-");
        this.key = material == null || material.isBlank() || (!local && defaultKey)
                ? null : sha256(material.getBytes(StandardCharsets.UTF_8));
    }

    public boolean available() {
        return key != null;
    }

    public byte[] encrypt(String plaintext) {
        if (!available()) {
            throw new ForgeException(ErrorCodes.CHANNEL_SECRET_KEY_MISSING, HttpStatus.SERVICE_UNAVAILABLE,
                    "渠道密钥加密密钥未配置，无法保存飞书凭据");
        }
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + IV_LENGTH + ciphertext.length)
                    .put(VERSION).put(iv).put(ciphertext).array();
        } catch (Exception ex) {
            throw ForgeException.internal(ErrorCodes.INTERNAL_ERROR, "渠道凭据加密失败", ex);
        }
    }

    public String decrypt(byte[] payload) {
        if (payload == null || payload.length <= 1 + IV_LENGTH) {
            return null;
        }
        if (!available()) {
            throw new ForgeException(ErrorCodes.CHANNEL_SECRET_KEY_MISSING, HttpStatus.SERVICE_UNAVAILABLE,
                    "渠道密钥加密密钥未配置，无法读取飞书凭据");
        }
        try {
            ByteBuffer buffer = ByteBuffer.wrap(payload);
            byte version = buffer.get();
            if (version != VERSION) {
                throw new IllegalArgumentException("未知的密文版本");
            }
            byte[] iv = new byte[IV_LENGTH];
            buffer.get(iv);
            byte[] ciphertext = new byte[buffer.remaining()];
            buffer.get(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new ForgeException(ErrorCodes.CHANNEL_DECRYPT_FAILED, HttpStatus.INTERNAL_SERVER_ERROR,
                    "渠道凭据解密失败，请检查 FORGE_CHANNEL_ENCRYPTION_KEY 是否变更", java.util.List.of(), ex);
        }
    }

    public static String mask(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            return null;
        }
        String trimmed = plaintext.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        return "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String encode(byte[] payload) {
        return payload == null ? null : Base64.getEncoder().encodeToString(payload);
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
