package com.forge.common.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpSecurityTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void schemaValidationRejectsMissingRequiredAndUndeclaredFields() throws Exception {
        var schema = json.readTree("""
                {"type":"object","properties":{"message":{"type":"string","minLength":1}},
                 "required":["message"],"additionalProperties":false}
                """);
        assertThat(JsonSchemaValidator.validate(schema, json.readTree("{\"message\":\"hi\"}")).valid())
                .isTrue();
        assertThat(JsonSchemaValidator.validate(schema, json.readTree("{}")).errors())
                .anyMatch(error -> error.contains("message"));
        assertThat(JsonSchemaValidator.validate(schema, json.readTree("{\"message\":\"hi\",\"x\":1}")).valid())
                .isFalse();
    }

    @Test
    void schemaRegistrationFlagsOpenAdditionalProperties() throws Exception {
        var result = JsonSchemaValidator.validateSchema(json.readTree("""
                {"type":"object","properties":{"q":{"type":"string"}},"additionalProperties":true}
                """));
        assertThat(result.valid()).isTrue();
        assertThat(result.warnings()).anyMatch(warning -> warning.contains("additionalProperties"));
    }

    @Test
    void maskerRemovesPhoneEmailAndSecrets() {
        String masked = SensitiveDataMasker.maskText(
                "联系 13800138000 / alice@example.com，token=sk-abcdefghijkl");
        assertThat(masked).contains("138****8000").contains("***@example.com")
                .doesNotContain("13800138000").doesNotContain("alice@example.com")
                .doesNotContain("sk-abcdefghijkl");
        assertThat(SensitiveDataMasker.maskMap(Map.of("password", "p@ss", "note", "ok")))
                .containsEntry("password", "***").containsEntry("note", "ok");
    }

    @Test
    void cipherRoundTripsAndMasks() {
        CredentialCipher cipher = new CredentialCipher("local-test-master-key");
        byte[] encrypted = cipher.encrypt("mock-token");
        assertThat(new String(encrypted)).doesNotContain("mock-token");
        assertThat(cipher.decrypt(encrypted)).isEqualTo("mock-token");
        assertThat(CredentialCipher.mask("mock-token")).isEqualTo("****oken");
    }

    @Test
    void egressRejectsMetadataAndUndeclaredHosts() {
        assertThat(EgressGuard.validate("http://169.254.169.254/latest", List.of("169.254.169.254"), true)
                .allowed()).isFalse();
        assertThat(EgressGuard.validate("http://127.0.0.1:19090/mcp", List.of("example.com"), true)
                .allowed()).isFalse();
        assertThat(EgressGuard.validate("http://127.0.0.1:19090/mcp", List.of("127.0.0.1"), false)
                .allowed()).isFalse();
        assertThat(EgressGuard.validate("http://127.0.0.1:19090/mcp", List.of("127.0.0.1"), true)
                .allowed()).isTrue();
    }
}
