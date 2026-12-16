package com.forge.channel.feishu;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.ChannelAppConfig;
import com.forge.channel.config.ChannelProperties;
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

/** 使用本地 HTTP 模拟飞书开放平台，验证真实的 WebClient 请求，不 mock 方法调用。 */
class FeishuHttpApiClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentLinkedQueue<Captured> requests = new ConcurrentLinkedQueue<>();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private HttpServer server;
    private FeishuHttpApiClient client;
    private ChannelAppConfig app;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/open-apis/auth/v3/tenant_access_token/internal", exchange -> {
            tokenRequests.incrementAndGet();
            capture(exchange);
            respond(exchange, "{\"code\":0,\"tenant_access_token\":\"t-demo\",\"expire\":7200}");
        });
        server.createContext("/open-apis/contact/v3/users/ou_user", exchange -> {
            capture(exchange);
            respond(exchange, """
                    {"code":0,"data":{"user":{"open_id":"ou_user","user_id":"on_user",
                     "union_id":"un_1","name":"张三","email":"zhangsan@example.com",
                     "mobile":"13800000003","employee_no":"E1003"}}}
                    """);
        });
        server.createContext("/open-apis/bot/v3/info", exchange -> {
            capture(exchange);
            respond(exchange, "{\"code\":0,\"data\":{\"bot\":{\"open_id\":\"ou_bot\"}}}");
        });
        server.createContext("/open-apis/im/v1/chats/oc_group", exchange -> {
            capture(exchange);
            respond(exchange, "{\"code\":0,\"data\":{\"name\":\"项目群\"}}");
        });
        server.createContext("/open-apis/im/v1/messages", exchange -> {
            capture(exchange);
            respond(exchange, "{\"code\":0,\"data\":{\"message_id\":\"om_sent\"}}");
        });
        server.start();
        ChannelProperties properties = new ChannelProperties(
                "http://localhost:8084", "http://localhost:5173", "unit-test-secret",
                "http://127.0.0.1:" + server.getAddress().getPort(), 1048576, 300,
                "http://localhost:8082", "http://localhost:8081", 60000, 3000, 3);
        client = new FeishuHttpApiClient(WebClient.builder(), objectMapper, properties);
        app = new ChannelAppConfig(UUID.randomUUID(), UUID.randomUUID(), "feishu", "飞书应用",
                "cli_demo123456", "app-secret-1234567890", "encrypt-key-1234567890",
                "verify-token-123456", null, "active", true, "guide", false, List.of(),
                "default", null, null, null, OffsetDateTime.now());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sendsTextAndCachesTenantToken() {
        String first = client.sendText(app, "ou_user", "open_id", "你好");
        String second = client.sendText(app, "ou_user", "open_id", "再见");
        assertThat(first).isEqualTo("om_sent");
        assertThat(second).isEqualTo("om_sent");
        assertThat(tokenRequests.get()).isEqualTo(1);
        Captured send = requests.stream().filter(request -> request.path().contains("/im/v1/messages"))
                .findFirst().orElseThrow();
        assertThat(send.query()).contains("receive_id_type=open_id");
        assertThat(send.authorization()).isEqualTo("Bearer t-demo");
        assertThat(send.body()).contains("\"msg_type\":\"text\"")
                .contains("\"receive_id\":\"ou_user\"");
    }

    @Test
    void sendsInteractiveCard() {
        String messageId = client.sendCard(app, "oc_group", "chat_id",
                Map.of("header", Map.of("title", Map.of("content", "卡片"))));
        assertThat(messageId).isEqualTo("om_sent");
        Captured send = requests.stream().filter(request -> request.path().contains("/im/v1/messages"))
                .findFirst().orElseThrow();
        assertThat(send.query()).contains("receive_id_type=chat_id");
        assertThat(send.body()).contains("\"msg_type\":\"interactive\"");
    }

    @Test
    void readsUserBotAndChatProfile() {
        FeishuApiClient.FeishuUserProfile profile = client.userProfile(app, "ou_user");
        assertThat(profile.name()).isEqualTo("张三");
        assertThat(profile.email()).isEqualTo("zhangsan@example.com");
        assertThat(profile.employeeNo()).isEqualTo("E1003");
        assertThat(client.botOpenId(app)).isEqualTo("ou_bot");
        assertThat(client.chatName(app, "oc_group")).isEqualTo("项目群");
    }

    private void capture(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readAllBytes();
        requests.add(new Captured(exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                new String(body, StandardCharsets.UTF_8)));
    }

    private void respond(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private record Captured(String path, String query, String authorization, String body) {
        private JsonNode json(ObjectMapper mapper) {
            try {
                return mapper.readTree(body);
            } catch (Exception ex) {
                return null;
            }
        }
    }
}
