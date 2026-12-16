package com.forge.channel.feishu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.common.error.ForgeException;
import org.junit.jupiter.api.Test;

class FeishuEventParserTest {

    private final FeishuEventParser parser = new FeishuEventParser(new ObjectMapper());

    @Test
    void parsesP2pTextMessage() {
        var envelope = parser.envelope(parser.readTree("""
                {"schema":"2.0","header":{"event_id":"evt-1","event_type":"im.message.receive_v1",
                 "create_time":"1700000000000","app_id":"cli_demo","token":"verify-token"},
                 "event":{"sender":{"sender_id":{"open_id":"ou_user","user_id":"on_user","union_id":"un_1"},
                 "sender_type":"user"},"message":{"message_id":"om_1","chat_id":"oc_p2p",
                 "chat_type":"p2p","message_type":"text","create_time":"1700000000001",
                 "content":"{\\"text\\":\\"年假怎么申请？\\"}"}}}
                """));
        var message = parser.message(envelope.event());
        assertThat(envelope.eventId()).isEqualTo("evt-1");
        assertThat(message.group()).isFalse();
        assertThat(message.text()).isEqualTo("年假怎么申请？");
        assertThat(message.senderOpenId()).isEqualTo("ou_user");
        assertThat(message.createTime()).isEqualTo(1700000000001L);
    }

    @Test
    void parsesGroupMentionAndStripsPlaceholder() {
        var envelope = parser.envelope(parser.readTree("""
                {"schema":"2.0","header":{"event_id":"evt-2","event_type":"im.message.receive_v1"},
                 "event":{"sender":{"sender_id":{"open_id":"ou_user"},"sender_type":"user"},
                 "message":{"message_id":"om_2","chat_id":"oc_group","chat_type":"group",
                 "message_type":"text","create_time":"1700000000002",
                 "content":"{\\"text\\":\\"@_user_1 报销流程是什么\\"}",
                 "mentions":[{"key":"@_user_1","name":"Forge助手",
                 "id":{"open_id":"ou_bot","union_id":"un_bot"}}]}}}
                """));
        var message = parser.message(envelope.event());
        assertThat(message.group()).isTrue();
        assertThat(message.mentions()).hasSize(1);
        assertThat(message.mentions().get(0).openId()).isEqualTo("ou_bot");
        assertThat(message.text()).contains("@_user_1 报销流程");
    }

    @Test
    void parsesCardActionWithFormValue() {
        var envelope = parser.envelope(parser.readTree("""
                {"schema":"2.0","header":{"event_id":"evt-card","event_type":"card.action.trigger",
                 "token":"verify-token"},
                 "event":{"operator":{"open_id":"ou_user","user_id":"on_user"},
                 "action":{"tag":"button","value":{"action":"ticket_claim","ticketId":"t-1"},
                 "form_value":{"comment":"补充说明"}},
                 "context":{"open_message_id":"om_card","open_chat_id":"oc_group"}}}
                """));
        var action = parser.cardAction(envelope);
        assertThat(action.action()).isEqualTo("ticket_claim");
        assertThat(action.stringValue("ticketId")).isEqualTo("t-1");
        assertThat(action.formString("comment")).isEqualTo("补充说明");
        assertThat(action.messageId()).isEqualTo("om_card");
        assertThat(action.chatId()).isEqualTo("oc_group");
    }

    @Test
    void parsesUrlVerification() {
        var root = parser.readTree("{\"type\":\"url_verification\",\"challenge\":\"abc\",\"token\":\"t\"}");
        var verification = parser.urlVerification(root);
        assertThat(verification.challenge()).isEqualTo("abc");
        assertThat(verification.token()).isEqualTo("t");
    }

    @Test
    void rejectsEventWithoutId() {
        assertThatThrownBy(() -> parser.envelope(parser.readTree("{\"header\":{}}")))
                .isInstanceOf(ForgeException.class);
    }
}
