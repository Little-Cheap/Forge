package com.forge.channel.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.channel.message.ChannelRuntimeClient;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FeishuCardBuilderTest {

    private final FeishuCardBuilder builder = new FeishuCardBuilder();

    @Test
    void answerCardContainsFeedbackAndTicketButtons() {
        Map<String, Object> card = builder.answerCard("年假需要提前三个工作日申请。",
                List.of(new ChannelRuntimeClient.Citation(1, "员工手册", "年假规则", 0.9)),
                false, "session-1", "msg-1", "http://localhost:5173");
        String json = String.valueOf(card);
        assertThat(json).contains("feedback_positive", "feedback_negative", "ticket_form",
                "员工手册", "session-1");
    }

    @Test
    void groupAnswerTruncatesAndKeepsOneCitation() {
        String longAnswer = "答".repeat(600);
        Map<String, Object> card = builder.answerCard(longAnswer,
                List.of(new ChannelRuntimeClient.Citation(1, "文档一", "s", 0.9),
                        new ChannelRuntimeClient.Citation(2, "文档二", "s", 0.8)),
                true, "session-1", "msg-1", "http://localhost:5173");
        String json = String.valueOf(card);
        assertThat(json).contains("…").contains("文档一").doesNotContain("文档二");
    }

    @Test
    void ticketProgressCardUsesTicketStateForButtons() {
        ChannelRuntimeClient.TicketSnapshot ticket = new ChannelRuntimeClient.TicketSnapshot(
                "ticket-1", "T-001", "报销问题", "pending", "P2", "feishu_group",
                "user-1", "张三", null, null, "财务组", "session-1", OffsetDateTime.now());
        String json = String.valueOf(builder.ticketProgressCard(ticket, "ticket.created", "系统",
                "已收到", "http://localhost:5173", false));
        assertThat(json).contains("ticket_claim", "ticket_comment_form", "T-001", "财务组");
    }

    @Test
    void ticketFormContainsSubmitAction() {
        String json = String.valueOf(builder.ticketFormCard("session-1", true, "msg-1",
                "oc_group", "问题"));
        assertThat(json).contains("ticket_create_submit", "select_static", "description", "oc_group");
    }

    @Test
    void bindingCardDoesNotContainKnowledge() {
        String json = String.valueOf(builder.bindingCard("no_match", "http://localhost:5173"));
        assertThat(json).contains("identity_retry").doesNotContain("session");
    }
}
