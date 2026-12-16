package com.forge.channel.callback;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.channel.feishu.FeishuEventParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeishuDedupeKeysTest {

    @Test
    void sameCardActionProducesSameKeyForDoubleClick() {
        FeishuEventParser.CardAction first = new FeishuEventParser.CardAction("ou_user", null, null,
                "button", Map.of("action", "ticket_claim", "ticketId", "t-1"), Map.of(), "om_1",
                "oc_1", "token");
        FeishuEventParser.CardAction second = new FeishuEventParser.CardAction("ou_user", null, null,
                "button", Map.of("ticketId", "t-1", "action", "ticket_claim"), Map.of(), "om_1",
                "oc_1", "token");
        assertThat(FeishuDedupeKeys.action(first)).isEqualTo(FeishuDedupeKeys.action(second));
    }

    @Test
    void differentTicketOrOperatorProducesDifferentKey() {
        FeishuEventParser.CardAction base = new FeishuEventParser.CardAction("ou_user", null, null,
                "button", Map.of("action", "ticket_claim", "ticketId", "t-1"), Map.of(), "om_1",
                "oc_1", "token");
        FeishuEventParser.CardAction otherTicket = new FeishuEventParser.CardAction("ou_user", null,
                null, "button", Map.of("action", "ticket_claim", "ticketId", "t-2"), Map.of(), "om_1",
                "oc_1", "token");
        FeishuEventParser.CardAction otherUser = new FeishuEventParser.CardAction("ou_other", null,
                null, "button", Map.of("action", "ticket_claim", "ticketId", "t-1"), Map.of(), "om_1",
                "oc_1", "token");
        assertThat(FeishuDedupeKeys.action(base)).isNotEqualTo(FeishuDedupeKeys.action(otherTicket));
        assertThat(FeishuDedupeKeys.action(base)).isNotEqualTo(FeishuDedupeKeys.action(otherUser));
    }

    @Test
    void nonceAlwaysSameKeyForReplayProtection() {
        assertThat(FeishuDedupeKeys.nonce("abc")).isEqualTo("nonce:abc");
    }
}
