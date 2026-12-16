package com.forge.channel.wecom;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

/** 使用本地 HTTP 模拟企业微信服务端，验证真实 WebClient 请求，不 mock 方法调用。 */
class WeComHttpApiClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentLinkedQueue<Captured> requests = new ConcurrentLinkedQueue<>();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicInteger failuresRemaining = new AtomicInteger();
    private HttpServer server;
    private WeComHttpApiClient client;
    private WeComAppConfig app;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cgi-bin/gettoken", exchange -> {
            tokenRequests.incrementAndGet();
            capture(exchange);
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"at-demo\","
                    + "\"expires_in\":7200}");
        });
        server.createContext("/cgi-bin/user/get", exchange -> {
            capture(exchange);
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\",\"userid\":\"zhangsan\","
                    + "\"name\":\"张三\",\"alias\":\"E1003\",\"email\":\"zhangsan@example.com\","
                    + "\"mobile\":\"13800000003\",\"status\":1}");
        });
        server.createContext("/cgi-bin/agent/get", exchange -> {
            capture(exchange);
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\",\"agentid\":1000002,"
                    + "\"name\":\"Forge 助手\"}");
        });
        server.createContext("/cgi-bin/message/send", exchange -> {
            capture(exchange);
            if (failuresRemaining.getAndDecrement() > 0) {
                respond(exchange, "{\"errcode\":40014,\"errmsg\":\"invalid access_token\"}");
                return;
            }
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\",\"msgid\":\"wx_msg_1\"}");
        });
        server.createContext("/cgi-bin/appchat/send", exchange -> {
            capture(exchange);
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\"}");
        });
        server.start();
        ChannelProperties properties = new ChannelProperties(
                "http://localhost:8084", "http://localhost:5173", "unit-test-secret",
                "http://localhost:9", 1048576, 300, "http://localhost:8082",
                "http://localhost:8081", 60000, 3000, 3);
        WeComProperties weComProperties = new WeComProperties(
                "http://127.0.0.1:" + server.getAddress().getPort(), 3, "1000,5000,30000",
                "Forge助手");
        client = new WeComHttpApiClient(WebClient.builder(), objectMapper, properties,
                weComProperties);
        app = new WeComAppConfig(UUID.randomUUID(), UUID.randomUUID(), "wecom", "企业微信应用",
                "ww1234567890abcdef", 1000002L, "secret-value-123456", "callback-token",
                "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", null, "active", true, "guide",
                false, List.of(), "default", "Forge助手", null, null, null, null,
                OffsetDateTime.now());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void cachesAccessTokenAndReadsUserProfile() {
        WeComApiClient.WeComUser user = client.userProfile(app, "zhangsan");
        assertThat(user.name()).isEqualTo("张三");
        assertThat(user.alias()).isEqualTo("E1003");
        assertThat(user.email()).isEqualTo("zhangsan@example.com");
        assertThat(user.status()).isEqualTo(1);
        assertThat(user.active()).isTrue();
        assertThat(client.agentName(app)).isEqualTo("Forge 助手");
        assertThat(client.agentName(app)).isEqualTo("Forge 助手");
        assertThat(tokenRequests.get()).isEqualTo(1);
    }

    @Test
    void sendsTextToUser() {
        String messageId = client.sendText(app, WeComApiClient.TO_USER, "zhangsan", "你好");
        assertThat(messageId).isEqualTo("wx_msg_1");
        Captured send = last("/cgi-bin/message/send");
        assertThat(send.body()).contains("\"touser\":\"zhangsan\"")
                .contains("\"msgtype\":\"text\"")
                .contains("\"agentid\":1000002");
    }

    @Test
    void sendsMarkdownAndTemplateCard() {
        client.sendMarkdown(app, WeComApiClient.TO_USER, "zhangsan", "**答案**");
        Captured markdown = last("/cgi-bin/message/send");
        assertThat(markdown.body()).contains("\"msgtype\":\"markdown\"")
                .contains("**答案**");

        client.sendTemplateCard(app, WeComApiClient.TO_USER, "zhangsan",
                Map.of("card_type", "text_notice",
                        "main_title", Map.of("title", "工单已创建")));
        Captured card = last("/cgi-bin/message/send");
        assertThat(card.body()).contains("\"msgtype\":\"template_card\"")
                .contains("\"template_card\"").contains("工单已创建");
    }

    @Test
    void sendsToGroupWithoutAgentId() {
        String messageId = client.sendMarkdown(app, WeComApiClient.CHAT_ID, "wr_group_1",
                "群消息");
        assertThat(messageId).startsWith("wecom-");
        Captured send = last("/cgi-bin/appchat/send");
        assertThat(send.body()).contains("\"chatid\":\"wr_group_1\"")
                .contains("\"msgtype\":\"markdown\"")
                .doesNotContain("\"agentid\"");
    }

    @Test
    void surfacesWeComErrorCode() {
        failuresRemaining.set(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> client.sendText(app, WeComApiClient.TO_USER, "zhangsan", "hi"))
                .isInstanceOf(WeComApiClient.WeComApiException.class)
                .extracting(ex -> ((WeComApiClient.WeComApiException) ex).code())
                .isEqualTo(40014);
    }

    private Captured last(String path) {
        return requests.stream().filter(request -> request.path().equals(path))
                .reduce((first, second) -> second).orElseThrow();
    }

    private void capture(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        requests.add(new Captured(exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getQuery(),
                new String(body, StandardCharsets.UTF_8)));
    }

    private void respond(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private record Captured(String path, String query, String body) {
    }
}
