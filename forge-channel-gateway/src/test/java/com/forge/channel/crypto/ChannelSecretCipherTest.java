package com.forge.channel.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.channel.config.ChannelProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ChannelSecretCipherTest {

    private final ChannelProperties properties = new ChannelProperties(
            "http://localhost:8084", "http://localhost:5173", "unit-test-encryption-key",
            "http://localhost:9", 1048576, 300, "http://localhost:8082",
            "http://localhost:8081", 60000, 3000, 3);
    private final ChannelSecretCipher cipher = new ChannelSecretCipher(properties, "local");

    @Test
    void encryptsAndDecryptsWithoutPlaintextInCiphertext() {
        byte[] encrypted = cipher.encrypt("app-secret-value");
        assertThat(encrypted).isNotNull();
        assertThat(new String(encrypted, StandardCharsets.ISO_8859_1))
                .doesNotContain("app-secret-value");
        assertThat(cipher.decrypt(encrypted)).isEqualTo("app-secret-value");
    }

    @Test
    void randomIvProducesDifferentCiphertexts() {
        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"));
    }

    @Test
    void masksSecretsKeepingOnlyLastFour() {
        assertThat(ChannelSecretCipher.mask("abcdefgh1234")).isEqualTo("****1234");
        assertThat(ChannelSecretCipher.mask("abc")).isEqualTo("****");
        assertThat(ChannelSecretCipher.mask(null)).isNull();
    }

    @Test
    void missingKeyDisablesEncryption() {
        ChannelProperties blank = new ChannelProperties(
                "http://localhost:8084", "http://localhost:5173", "",
                "http://localhost:9", 1048576, 300, "http://localhost:8082",
                "http://localhost:8081", 60000, 3000, 3);
        assertThat(new ChannelSecretCipher(blank, "local").available()).isFalse();
    }

    @Test
    void defaultDevelopmentKeyIsRejectedOutsideLocal() {
        ChannelProperties defaults = new ChannelProperties(
                "http://localhost:8084", "http://localhost:5173", "local-dev-only-change-me",
                "http://localhost:9", 1048576, 300, "http://localhost:8082",
                "http://localhost:8081", 60000, 3000, 3);
        assertThat(new ChannelSecretCipher(defaults, "prod").available()).isFalse();
        assertThat(new ChannelSecretCipher(defaults, "local").available()).isTrue();
    }
}
