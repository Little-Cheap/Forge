package com.forge.channel.message;

import static org.assertj.core.api.Assertions.assertThat;

import com.forge.channel.feishu.FeishuEventParser;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChannelRoutingPolicyTest {

    private final FeishuEventParser.Mention bot =
            new FeishuEventParser.Mention("@_user_1", "Forge助手", "ou_bot", null, null, true);
    private final FeishuEventParser.Mention other =
            new FeishuEventParser.Mention("@_user_2", "张三", "ou_other", null, null, false);

    @Test
    void onlyUserMessagesAreAccepted() {
        assertThat(ChannelRoutingPolicy.senderAllowed("user")).isTrue();
        assertThat(ChannelRoutingPolicy.senderAllowed("app")).isFalse();
        assertThat(ChannelRoutingPolicy.senderAllowed("bot")).isFalse();
    }

    @Test
    void groupMessageRequiresBotMention() {
        assertThat(ChannelRoutingPolicy.mentioned("ou_bot", List.of(bot, other))).isTrue();
        assertThat(ChannelRoutingPolicy.mentioned("ou_bot", List.of(other))).isFalse();
        assertThat(ChannelRoutingPolicy.mentioned("ou_bot", List.of())).isFalse();
    }

    @Test
    void stripsMentionPlaceholdersAndCollapsesSpaces() {
        assertThat(ChannelRoutingPolicy.stripMentions("@_user_1  报销流程是什么", List.of(bot)))
                .isEqualTo("报销流程是什么");
    }

    @Test
    void olderMessageIsOutOfOrder() {
        OffsetDateTime last = OffsetDateTime.of(2026, 12, 16, 10, 0, 0, 0, ZoneOffset.UTC);
        assertThat(ChannelRoutingPolicy.outOfOrder(last.minusMinutes(1).toInstant().toEpochMilli(), last))
                .isTrue();
        assertThat(ChannelRoutingPolicy.outOfOrder(last.plusMinutes(1).toInstant().toEpochMilli(), last))
                .isFalse();
        assertThat(ChannelRoutingPolicy.outOfOrder(0, last)).isFalse();
    }
}
