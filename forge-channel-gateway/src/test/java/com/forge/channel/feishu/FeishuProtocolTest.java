package com.forge.channel.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.channel.config.ChannelProperties;
import com.forge.common.error.ForgeException;
import com.forge.common.error.ErrorCodes;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.util.LinkedMultiValueMap;

class FeishuProtocolTest {

    private static final String ENCRYPT_KEY = "feishu-test-encrypt-key-123456";
    private static final String BODY =
            "{\"schema\":\"2.0\",\"header\":{\"event_id\":\"evt_fixture_001\"}}";
    private static final String EXPECTED_SIGNATURE =
            "cc4dfbb1287ff8c2d431211628957f99e435e8b8aced3dbe04bb3e0817a81ad9";
    private static final String CIPHER =
            "AAECAwQFBgcICQoLDA0OD1Rc+qt/W0KLFR9GzGNvsKbolbOQsNLXyxLj6ErpN4dzkr8Y4w4QeDo3JjF6ct0OouWpiUcSyAv5sl/Kxw+gRl0=";

    private final ChannelProperties properties = new ChannelProperties(
            "http://localhost:8084", "http://localhost:5173", "unit-test-secret",
            "http://localhost:9", 1048576, 300, "http://localhost:8082",
            "http://localhost:8081", 60000, 3000, 3);
    private final FeishuSignatureVerifier verifier = new FeishuSignatureVerifier(properties);

    @Test
    void signatureMatchesFixedFixture() {
        assertThat(FeishuCrypto.signature("1700000000", "nonce_fixture", ENCRYPT_KEY, BODY))
                .isEqualTo(EXPECTED_SIGNATURE);
    }

    @Test
    void decryptsEncryptedEventFixture() {
        assertThat(FeishuCrypto.decrypt(CIPHER, ENCRYPT_KEY)).isEqualTo(BODY);
    }

    @Test
    void acceptsValidSignature() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String signature = FeishuCrypto.signature(timestamp, "nonce-1", ENCRYPT_KEY, BODY);
        HttpHeaders headers = new HttpHeaders();
        headers.set(FeishuSignatureVerifier.HEADER_TIMESTAMP, timestamp);
        headers.set(FeishuSignatureVerifier.HEADER_NONCE, "nonce-1");
        headers.set(FeishuSignatureVerifier.HEADER_SIGNATURE, signature);
        assertThat(verifier.verify(headers, BODY, ENCRYPT_KEY)).isEqualTo("nonce-1");
    }

    @Test
    void rejectsTamperedSignature() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        HttpHeaders headers = new HttpHeaders();
        headers.set(FeishuSignatureVerifier.HEADER_TIMESTAMP, timestamp);
        headers.set(FeishuSignatureVerifier.HEADER_NONCE, "nonce-1");
        headers.set(FeishuSignatureVerifier.HEADER_SIGNATURE, "0".repeat(64));
        assertThatThrownBy(() -> verifier.verify(headers, BODY, ENCRYPT_KEY))
                .isInstanceOf(ForgeException.class)
                .extracting(ex -> ((ForgeException) ex).getCode())
                .isEqualTo(ErrorCodes.CHANNEL_SIGNATURE_INVALID);
    }

    @Test
    void rejectsStaleTimestamp() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond() - 1000);
        String signature = FeishuCrypto.signature(timestamp, "nonce-1", ENCRYPT_KEY, BODY);
        HttpHeaders headers = new HttpHeaders();
        headers.set(FeishuSignatureVerifier.HEADER_TIMESTAMP, timestamp);
        headers.set(FeishuSignatureVerifier.HEADER_NONCE, "nonce-1");
        headers.set(FeishuSignatureVerifier.HEADER_SIGNATURE, signature);
        assertThatThrownBy(() -> verifier.verify(headers, BODY, ENCRYPT_KEY))
                .isInstanceOf(ForgeException.class);
    }

    @Test
    void rejectsMissingHeaders() {
        HttpHeaders headers = new HttpHeaders(new LinkedMultiValueMap<>());
        assertThatThrownBy(() -> verifier.verify(headers, BODY, ENCRYPT_KEY))
                .isInstanceOf(ForgeException.class);
    }
}
