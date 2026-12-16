package com.forge.channel.wecom;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 企业微信回调验签：token + timestamp + nonce + 密文 计算 SHA1 签名并做时间窗校验。
 * 失败统一 401 且不返回具体原因，避免被用来探测 token。
 */
@Component
public class WeComSignatureVerifier {

    private final ChannelProperties properties;

    public WeComSignatureVerifier(ChannelProperties properties) {
        this.properties = properties;
    }

    /** 校验签名并返回 nonce（供回调去重使用）。 */
    public String verify(String token, String timestamp, String nonce, String encrypt,
                         String signature) {
        if (blank(token) || blank(timestamp) || blank(nonce) || blank(signature)) {
            throw invalid("企业微信回调缺少签名参数");
        }
        if (nonce.length() > 128) {
            throw invalid("企业微信回调 nonce 过长");
        }
        long seconds;
        try {
            seconds = Long.parseLong(timestamp.strip());
        } catch (NumberFormatException ex) {
            throw invalid("企业微信回调时间戳不合法");
        }
        long skew = Math.abs(Instant.now().getEpochSecond() - seconds);
        if (skew > properties.signatureToleranceSeconds()) {
            throw invalid("企业微信回调时间戳超出允许窗口");
        }
        String expected = WeComCrypto.signature(token, timestamp, nonce, encrypt);
        if (!WeComCrypto.constantTimeEquals(expected, signature)) {
            throw invalid("企业微信回调签名不匹配");
        }
        return nonce;
    }

    private ForgeException invalid(String message) {
        return new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED, message);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
