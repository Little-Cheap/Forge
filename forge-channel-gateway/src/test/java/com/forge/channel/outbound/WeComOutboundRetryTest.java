package com.forge.channel.outbound;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forge.channel.app.WeComAppConfig;
import com.forge.channel.app.WeComAppLookup;
import com.forge.channel.audit.ChannelAuditClient;
import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
import com.forge.channel.wecom.WeComApiClient;
import com.forge.channel.wecom.WeComHttpApiClient;
import com.forge.common.config.ForgeProperties;
import com.forge.common.tenant.IsolationLevel;
import com.forge.common.tenant.TenantContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 出站重试用例：本地 mock 企业微信服务 + 内存出站仓库，验证 1s/5s/30s 退避策略的
 * 重试次数、成功状态与最终 dead 状态，不依赖数据库与 Docker。
 */
class WeComOutboundRetryTest {

    private static final UUID TENANT_ID = UUID.fromString("018f0000-0000-7000-8000-000000000001");

    private final ConcurrentLinkedQueue<String> sends = new ConcurrentLinkedQueue<>();
    private final AtomicInteger failuresRemaining = new AtomicInteger();
    private HttpServer server;
    private WeComOutboundService service;
    private WeComAppConfig app;
    private InMemoryRepository repository;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cgi-bin/gettoken", exchange -> respond(exchange,
                "{\"errcode\":0,\"access_token\":\"at-demo\",\"expires_in\":7200}"));
        server.createContext("/cgi-bin/message/send", exchange -> {
            sends.add(pathWithBody(exchange, "/cgi-bin/message/send"));
            if (failuresRemaining.getAndDecrement() > 0) {
                respond(exchange, "{\"errcode\":45009,\"errmsg\":\"api freq out of limit\"}");
                return;
            }
            respond(exchange, "{\"errcode\":0,\"msgid\":\"wx_ok_1\"}");
        });
        server.createContext("/cgi-bin/appchat/send", exchange -> {
            sends.add(pathWithBody(exchange, "/cgi-bin/appchat/send"));
            respond(exchange, "{\"errcode\":0}");
        });
        server.start();

        ChannelProperties channelProperties = new ChannelProperties(
                "http://localhost:8084", "http://localhost:5173", "unit-test-secret",
                "http://localhost:9", 1048576, 300, "http://localhost:8082",
                "http://localhost:8081", 60000, 3000, 3);
        WeComProperties weComProperties = new WeComProperties(
                "http://127.0.0.1:" + server.getAddress().getPort(), 3, "0,0,0", "Forge助手");
        WeComApiClient apiClient = new WeComHttpApiClient(WebClient.builder(),
                new ObjectMapper(), channelProperties, weComProperties);
        app = new WeComAppConfig(UUID.randomUUID(), TENANT_ID, "wecom", "企业微信应用",
                "ww1234567890abcdef", 1000002L, "secret-value-123456", "callback-token",
                "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", null, "active", true, "guide",
                false, List.of(), "default", "Forge助手", null, null, null, null,
                OffsetDateTime.now());
        WeComAppLookup lookup = new WeComAppLookup() {
            @Override
            public Optional<WeComAppConfig> findById(TenantContext tenant, UUID appId) {
                return Optional.of(app);
            }
        };
        repository = new InMemoryRepository();
        ChannelAuditClient auditClient = new ChannelAuditClient(forgeProperties(),
                channelProperties);
        service = new WeComOutboundService(repository, lookup, apiClient, weComProperties,
                auditClient, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void retriesWithBackoffThenSucceeds() {
        failuresRemaining.set(2);
        WeComOutboundRepository.WeComOutboundMessage message = repository.insert(
                "text", "touser", "zhangsan", "你好");

        service.sendWithRetry(TENANT_ID, message.id());

        WeComOutboundRepository.WeComOutboundMessage row = repository.get(message.id());
        assertThat(row.status()).isEqualTo("sent");
        assertThat(row.retryCount()).isEqualTo(2);
        assertThat(sends).hasSize(3);
    }

    @Test
    void marksDeadAfterMaxAttempts() {
        failuresRemaining.set(99);
        WeComOutboundRepository.WeComOutboundMessage message = repository.insert(
                "markdown", "touser", "zhangsan", "**答案**");

        service.sendWithRetry(TENANT_ID, message.id());

        WeComOutboundRepository.WeComOutboundMessage row = repository.get(message.id());
        assertThat(row.status()).isEqualTo("dead");
        assertThat(row.retryCount()).isEqualTo(3);
        assertThat(sends).hasSize(3);
    }

    @Test
    void groupTemplateCardFallsBackToMarkdown() {
        Map<String, Object> card = Map.of("card_type", "text_notice");
        boolean inserted = service.enqueueCard(tenant(), app, WeComApiClient.CHAT_ID, "wr_group_1",
                null, card, "工单已创建", "ticket:1");
        assertThat(inserted).isTrue();

        WeComOutboundRepository.WeComOutboundMessage message =
                repository.only().orElseThrow();
        assertThat(message.msgType()).isEqualTo("markdown");
        assertThat(message.content()).isEqualTo("工单已创建");
        waitForStatus(message.id(), "sent");
        assertThat(sends).hasSize(1);
        assertThat(sends.poll()).contains("/cgi-bin/appchat/send")
                .contains("\"msgtype\":\"markdown\"").doesNotContain("template_card");
    }

    private void waitForStatus(UUID outboundId, String expected) {
        for (int attempt = 0; attempt < 40; attempt += 1) {
            if (expected.equals(repository.get(outboundId).status())) {
                return;
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(repository.get(outboundId).status()).isEqualTo(expected);
    }

    @Test
    void duplicateNotifyKeyIsIgnored() {
        WeComOutboundRepository.WeComOutboundMessage first = repository.insert(
                "text", "touser", "zhangsan", "第一次", "notify-1");
        WeComOutboundRepository.WeComOutboundMessage second = repository.insert(
                "text", "touser", "zhangsan", "第二次", "notify-1");
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        assertThat(repository.size()).isEqualTo(1);
    }

    private TenantContext tenant() {
        return new TenantContext(TENANT_ID, null, null, Set.of(), Set.of(), IsolationLevel.L0, null);
    }

    private String pathWithBody(HttpExchange exchange, String path) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return path + " " + body;
    }

    private void respond(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private ForgeProperties forgeProperties() {
        return new ForgeProperties("local", "forge-channel-gateway",
                new ForgeProperties.Auth(ForgeProperties.Auth.Mode.dev),
                new ForgeProperties.Tenancy(TENANT_ID,
                        UUID.fromString("018f0000-0000-7000-8000-000000000101"), "demo",
                        List.of("tenant_admin")),
                new ForgeProperties.Internal("local-internal-token"),
                new ForgeProperties.Audit(false, 200),
                new ForgeProperties.Gateway("http://localhost:8083", 3000),
                new ForgeProperties.Mcp("", 5, 30, 60, true));
    }

    /** 内存仓库：行为与 ch.outbound_message 的状态机保持一致，仅用于测试。 */
    private static final class InMemoryRepository implements WeComOutboundRepository {

        private final Map<UUID, WeComOutboundMessage> rows = new LinkedHashMap<>();

        WeComOutboundMessage insert(String msgType, String receiveIdType, String receiveId,
                                    String content) {
            return insert(msgType, receiveIdType, receiveId, content, null);
        }

        WeComOutboundMessage insert(String msgType, String receiveIdType, String receiveId,
                                    String content, String notifyKey) {
            if (notifyKey != null && rows.values().stream()
                    .anyMatch(row -> notifyKey.equals(row.notifyKey()))) {
                return rows.values().stream()
                        .filter(row -> notifyKey.equals(row.notifyKey())).findFirst().orElseThrow();
            }
            WeComOutboundMessage message = new WeComOutboundMessage(UUID.randomUUID(), TENANT_ID,
                    UUID.fromString("018f0000-0000-7000-8000-0000000000aa"), receiveIdType,
                    receiveId, null, msgType, content, null, notifyKey, "pending", 0);
            rows.put(message.id(), message);
            return message;
        }

        @Override
        public boolean insert(WeComOutboundMessage message) {
            if (message.notifyKey() != null && rows.values().stream()
                    .anyMatch(row -> message.notifyKey().equals(row.notifyKey()))) {
                return false;
            }
            rows.put(message.id(), message);
            return true;
        }

        @Override
        public Optional<WeComOutboundMessage> load(UUID tenantId, UUID outboundId) {
            return Optional.ofNullable(rows.get(outboundId));
        }

        @Override
        public void markSending(UUID tenantId, UUID outboundId) {
            replace(outboundId, "sending", -1, null);
        }

        @Override
        public void markSent(UUID tenantId, UUID outboundId, String providerMessageId) {
            replace(outboundId, "sent", -1, null);
        }

        @Override
        public void markFailed(UUID tenantId, UUID outboundId, int retryCount, String error,
                               double nextRetrySeconds, boolean terminal) {
            replace(outboundId, terminal ? "dead" : "failed", retryCount, error);
        }

        WeComOutboundMessage get(UUID id) {
            return rows.get(id);
        }

        Optional<WeComOutboundMessage> only() {
            return rows.values().stream().findFirst();
        }

        int size() {
            return rows.size();
        }

        private void replace(UUID id, String status, int retryCount, String error) {
            WeComOutboundMessage row = rows.get(id);
            if (row == null) {
                return;
            }
            rows.put(id, new WeComOutboundMessage(row.id(), row.tenantId(), row.appId(),
                    row.receiveIdType(), row.receiveId(), row.replyTo(), row.msgType(),
                    row.content(), row.cardJson(), row.notifyKey(), status,
                    retryCount >= 0 ? retryCount : row.retryCount()));
        }
    }
}
