package com.forge.common.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HashesTest {

    @Test
    void canonicalJsonIsIndependentOfInsertionOrder() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("tenantId", "t1");
        first.put("seq", 1);
        first.put("action", "tenant.update");

        Map<String, Object> second = new LinkedHashMap<>();
        second.put("action", "tenant.update");
        second.put("seq", 1);
        second.put("tenantId", "t1");

        assertThat(Hashes.canonicalJson(first)).isEqualTo(Hashes.canonicalJson(second));
    }

    @Test
    void sha256IsStableAndChained() {
        String genesis = Hashes.sha256Hex(Hashes.canonicalJson(Map.of("seq", 1)));
        String next = Hashes.sha256Hex(genesis + Hashes.canonicalJson(Map.of("seq", 2)));

        assertThat(genesis).hasSize(64);
        assertThat(next).hasSize(64).isNotEqualTo(genesis);
        assertThat(next).isEqualTo(Hashes.sha256Hex(genesis + Hashes.canonicalJson(Map.of("seq", 2))));
    }
}
