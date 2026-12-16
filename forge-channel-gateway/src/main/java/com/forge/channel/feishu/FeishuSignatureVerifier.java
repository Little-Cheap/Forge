package com.forge.channel.feishu;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 飞书回调验签：时间戳、nonce 与签名三项都校验；时间偏差超过容忍窗口直接拒绝。
 * 失败统一 401，不返回具体原因，避免被用来探测密钥。
 */
@Component
public class FeishuSignatureVerifier {

    public static final String HEADER_TIMESTAMP = "X-Lark-Request-Timestamp";
    public static final String HEADER_NONCE = "X-Lark-Request-Nonce";
    public static final String HEADER_SIGNATURE = "X-Lark-Signature";

    private final ChannelProperties properties;

    public FeishuSignatureVerifier(ChannelProperties properties) {
        this.properties = properties;
    }

    public String verify(HttpHeaders headers, String rawBody, String encryptKey) {
        String timestamp = headers.getFirst(HEADER_TIMESTAMP);
        String nonce = headers.getFirst(HEADER_NONCE);
        String signature = headers.getFirst(HEADER_SIGNATURE);
        if (timestamp == null || nonce == null || signature == null
                || timestamp.isBlank() || nonce.isBlank() || signature.isBlank()) {
            throw invalid("飞书回调缺少签名头");
        }
        if (nonce.length() > 128) {
            throw invalid("飞书回调 nonce 过长");
        }
        long seconds;
        try {
            seconds = Long.parseLong(timestamp);
        } catch (NumberFormatException ex) {
            throw invalid("飞书回调时间戳不合法");
        }
        long skew = Math.abs(Instant.now().getEpochSecond() - seconds);
        if (skew > properties.signatureToleranceSeconds()) {
            throw invalid("飞书回调时间戳超出允许窗口");
        }
        String expected = FeishuCrypto.signature(timestamp, nonce, encryptKey, rawBody);
        if (!FeishuCrypto.constantTimeEquals(expected, signature)) {
            throw invalid("飞书回调签名不匹配");
        }
        return nonce;
    }

    private ForgeException invalid(String message) {
        return new ForgeException(ErrorCodes.CHANNEL_SIGNATURE_INVALID, HttpStatus.UNAUTHORIZED, message);
    }
}
