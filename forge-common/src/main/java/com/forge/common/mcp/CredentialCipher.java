package com.forge.common.mcp;

import com.forge.common.util.Hashes;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 凭据信封加密：AES-256-GCM，密文格式 iv(12B) || ciphertext+tag。
 *
 * <p>密钥由部署环境注入（KMS 解封后的数据密钥）；本地开发允许使用固定测试密钥，
 * 但生产环境启动时必须显式配置，否则拒绝保存任何凭据。
 */
public final class CredentialCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public CredentialCipher(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            throw new IllegalArgumentException("MCP 凭据主密钥不能为空");
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(masterKey);
        } catch (IllegalArgumentException ex) {
            keyBytes = masterKey.getBytes(StandardCharsets.UTF_8);
        }
        if (keyBytes.length < 32) {
            keyBytes = sha256(masterKey.getBytes(StandardCharsets.UTF_8));
        }
        this.key = new SecretKeySpec(java.util.Arrays.copyOf(keyBytes, 32), "AES");
    }

    public byte[] encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
            return payload;
        } catch (Exception ex) {
            throw new IllegalStateException("凭据加密失败", ex);
        }
    }

    public String decrypt(byte[] payload) {
        try {
            if (payload == null || payload.length <= IV_LENGTH) {
                throw new IllegalArgumentException("凭据密文长度不合法");
            }
            byte[] iv = java.util.Arrays.copyOfRange(payload, 0, IV_LENGTH);
            byte[] encrypted = java.util.Arrays.copyOfRange(payload, IV_LENGTH, payload.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("凭据解密失败", ex);
        }
    }

    public static String fingerprint(String plaintext) {
        return Hashes.sha256Hex(plaintext);
    }

    public static String mask(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) {
            return null;
        }
        if (plaintext.length() <= 4) {
            return "****";
        }
        return "****" + plaintext.substring(plaintext.length() - 4);
    }

    private static byte[] sha256(byte[] value) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
