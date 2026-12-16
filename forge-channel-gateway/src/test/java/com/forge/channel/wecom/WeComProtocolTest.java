package com.forge.channel.wecom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.channel.config.ChannelProperties;
import com.forge.channel.message.WeComRoutingPolicy;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 企业微信协议层用例：用固定样例校验 SHA1 验签、AES-256-CBC 解密与 receiveid 校验，
 * 样例由独立的 Python/OpenSSL 实现生成，避免「自己加密自己解密」的假通过。
 */
class WeComProtocolTest {

    private static final String TOKEN = "forge-wecom-token-2026";
    private static final String AES_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
    private static final String CORP_ID = "ww1234567890abcdef";
    private static final String TIMESTAMP = "1765900000";
    private static final String NONCE = "nonce_fixture";
    private static final String CIPHER = "+d8GJwMK/obFkdmn1gG9GvngpuQ1F+0uJZ6vGr8UHKosAAV7vqrFQ+t3/XKu77ms"
            + "69i0jPY93p7HckjY5Zy93vOqJY8aWYs7bWDhkWRmFVi7RIQJEJkxKuYW+aRZVols87v7HdKB6sC5dfrzdMU3tclZnaLu"
            + "X8FExDM+/8OYH5C+s9v7mX7LETRSTLICpxoidJBdB4dQbBT5TQzlPQXQc8h/vCR0KuTblkEQK2omNcN4a8sA87GpHfvsY"
            + "P+nIpV9J/BtJUbjZ/1FfLzpn1ZXll0H+1Hw8/L2z1rKodp9uhzaaw8ziOkhluWe8WAp/xvTqXT0/ksEBAS78XGl+2MiV"
            + "WrdaPEB98jd3lDjEqPMDB7mlxqwjQOFRdoVZkSSjs0hb2CZ3JaSwFTGTChaYk1Uccc08GvbKJLLnimWmjx7A9BphNVtN"
            + "9uWyoKtyLKoGG3KwoofObRyZ+UsGFMzMQK3Mw==";
    private static final String SIGNATURE = "275284b8dd010eb4f7a707b1f59f5c761fb9d85c";
    private static final String ECHO_CIPHER = "OMhUIaZn8MdN+siJ8KlTqlg1OLnlKBju8lnDDFSmAaf8ryB0D8bI7ieHqEBl"
            + "gCS2RfDaQalUQhwcKxo9WAMJww==";
    private static final String ECHO_SIGNATURE = "b50d9cbffaeb0f93df3da4574dd687afb14b462b";

    private final ChannelProperties properties = new ChannelProperties(
            "http://localhost:8084", "http://localhost:5173", "unit-test-secret",
            "http://localhost:9", 1048576, 300, "http://localhost:8082",
            "http://localhost:8081", 60000, 3000, 3);
    private final WeComSignatureVerifier verifier = new WeComSignatureVerifier(properties);
    private final WeComEventParser parser = new WeComEventParser();

    @Test
    void signatureMatchesIndependentFixture() {
        assertThat(WeComCrypto.signature(TOKEN, TIMESTAMP, NONCE, CIPHER)).isEqualTo(SIGNATURE);
        assertThat(WeComCrypto.signature(TOKEN, TIMESTAMP, NONCE, ECHO_CIPHER))
                .isEqualTo(ECHO_SIGNATURE);
    }

    @Test
    void decryptsMessageFixture() {
        String xml = WeComCrypto.decrypt(CIPHER, AES_KEY, CORP_ID);
        assertThat(xml).contains("<FromUserName><![CDATA[zhangsan]]></FromUserName>")
                .contains("帮我查一下退款政策")
                .contains("<MsgId>7123456789012345678</MsgId>");
        WeComEventParser.Inbound inbound = parser.inbound(xml);
        assertThat(inbound.msgType()).isEqualTo("text");
        assertThat(inbound.fromUser()).isEqualTo("zhangsan");
        assertThat(inbound.group()).isFalse();
        assertThat(parser.dedupeKey(inbound)).isEqualTo("msg:7123456789012345678");
    }

    @Test
    void decryptsEchoStrFixture() {
        assertThat(WeComCrypto.decrypt(ECHO_CIPHER, AES_KEY, CORP_ID)).isEqualTo("echo-plain-12345");
    }

    @Test
    void rejectsReceiveIdMismatch() {
        assertThatThrownBy(() -> WeComCrypto.decrypt(CIPHER, AES_KEY, "ww_other_corp"))
                .isInstanceOf(WeComCrypto.WeComReceiveIdMismatchException.class);
    }

    @Test
    void encryptDecryptRoundTrip() {
        String xml = "<xml><Content><![CDATA[年假怎么算]]></Content></xml>";
        String cipher = WeComCrypto.encrypt(xml, AES_KEY, CORP_ID);
        assertThat(WeComCrypto.decrypt(cipher, AES_KEY, CORP_ID)).isEqualTo(xml);
    }

    @Test
    void rejectsInvalidEncodingAesKey() {
        assertThat(WeComCrypto.validEncodingAesKey("too-short")).isFalse();
        assertThat(WeComCrypto.validEncodingAesKey(AES_KEY)).isTrue();
        assertThatThrownBy(() -> WeComCrypto.decrypt(CIPHER, "not-a-valid-key", CORP_ID))
                .isInstanceOf(WeComCrypto.WeComProtocolException.class);
    }

    @Test
    void verifierAcceptsValidSignature() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String signature = WeComCrypto.signature(TOKEN, timestamp, "nonce-1", ECHO_CIPHER);
        assertThat(verifier.verify(TOKEN, timestamp, "nonce-1", ECHO_CIPHER, signature))
                .isEqualTo("nonce-1");
    }

    @Test
    void verifierRejectsTamperedSignature() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        assertThatThrownBy(() -> verifier.verify(TOKEN, timestamp, "nonce-1", ECHO_CIPHER,
                "0".repeat(40)))
                .isInstanceOf(ForgeException.class)
                .extracting(ex -> ((ForgeException) ex).getCode())
                .isEqualTo(ErrorCodes.CHANNEL_SIGNATURE_INVALID);
    }

    @Test
    void verifierRejectsStaleTimestamp() {
        String timestamp = String.valueOf(Instant.now().getEpochSecond() - 1000);
        String signature = WeComCrypto.signature(TOKEN, timestamp, "nonce-1", ECHO_CIPHER);
        assertThatThrownBy(() -> verifier.verify(TOKEN, timestamp, "nonce-1", ECHO_CIPHER,
                signature)).isInstanceOf(ForgeException.class);
    }

    @Test
    void verifierRejectsMissingHeaders() {
        assertThatThrownBy(() -> verifier.verify(TOKEN, null, null, ECHO_CIPHER, null))
                .isInstanceOf(ForgeException.class);
    }

    @Test
    void parsesGroupMessageAndMentionedList() {
        String xml = """
                <xml><ToUserName><![CDATA[ww1234567890abcdef]]></ToUserName>
                <FromUserName><![CDATA[lisi]]></FromUserName><CreateTime>1765900100</CreateTime>
                <MsgType><![CDATA[text]]></MsgType><Content><![CDATA[@Forge助手 报销流程]]></Content>
                <MsgId>7123456789012345679</MsgId><ChatId><![CDATA[wr_group_1]]></ChatId>
                <ChatType><![CDATA[group]]></ChatType>
                <MentionedList><![CDATA[Forge助手]]></MentionedList></xml>
                """;
        WeComEventParser.Inbound inbound = parser.inbound(xml);
        assertThat(inbound.group()).isTrue();
        assertThat(inbound.chatId()).isEqualTo("wr_group_1");
        assertThat(WeComRoutingPolicy.mentioned("Forge助手", inbound.content(),
                inbound.mentionedList())).isTrue();
        assertThat(WeComRoutingPolicy.stripMention(inbound.content(), "Forge助手"))
                .isEqualTo("报销流程");
    }

    @Test
    void parsesSubscribeEvent() {
        String xml = """
                <xml><ToUserName><![CDATA[ww1234567890abcdef]]></ToUserName>
                <FromUserName><![CDATA[wangwu]]></FromUserName><CreateTime>1765900200</CreateTime>
                <MsgType><![CDATA[event]]></MsgType><Event><![CDATA[subscribe]]></Event>
                <AgentID>1000002</AgentID></xml>
                """;
        WeComEventParser.Inbound inbound = parser.inbound(xml);
        assertThat(parser.isEvent(inbound)).isTrue();
        assertThat(inbound.event()).isEqualTo("subscribe");
        assertThat(parser.dedupeKey(inbound)).startsWith("event:subscribe:wangwu:1765900200");
    }

    @Test
    void rejectsMalformedXml() {
        assertThatThrownBy(() -> parser.inbound("<xml><FromUserName>a</FromUserName>"))
                .isInstanceOf(WeComCrypto.WeComProtocolException.class);
        assertThatThrownBy(() -> parser.outer("<xml></xml>")).isInstanceOf(ForgeException.class);
    }

    @Test
    void routingPolicyCoversMentionTransferAndOrdering() {
        assertThat(WeComRoutingPolicy.textSupported("text")).isTrue();
        assertThat(WeComRoutingPolicy.textSupported("image")).isFalse();
        assertThat(WeComRoutingPolicy.mentioned("Forge助手", "帮我看看", null)).isFalse();
        assertThat(WeComRoutingPolicy.mentioned("Forge助手", "帮我看看", "Forge助手,张三")).isTrue();
        assertThat(WeComRoutingPolicy.transferRequest("转人工")).isTrue();
        assertThat(WeComRoutingPolicy.transferRequest("请帮我转人工")).isFalse();
        OffsetDateTime last = OffsetDateTime.ofInstant(Instant.ofEpochSecond(1765900100),
                ZoneOffset.UTC);
        assertThat(WeComRoutingPolicy.outOfOrder(1765900000, last)).isTrue();
        assertThat(WeComRoutingPolicy.outOfOrder(1765900200, last)).isFalse();
        assertThat(WeComRoutingPolicy.outOfOrder(0, last)).isFalse();
    }

    @Test
    void messageBuilderSplitsLongAnswers() {
        WeComMessageBuilder builder = new WeComMessageBuilder();
        List<String> segments = builder.chunk("第一段".repeat(400) + "\n\n" + "第二段".repeat(400), 500);
        assertThat(segments).hasSizeGreaterThan(1);
        assertThat(segments).allSatisfy(segment -> assertThat(segment.length()).isLessThanOrEqualTo(500));
    }
}
