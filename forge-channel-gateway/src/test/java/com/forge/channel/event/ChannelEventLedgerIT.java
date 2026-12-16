package com.forge.channel.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 渠道事件表与 RLS 的集成用例：验证 event_id / external_message_id 幂等、
 * nonce 去重键与租户隔离。需要 Docker，未安装 Docker 时自动跳过。
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class ChannelEventLedgerIT {

    private static final UUID TENANT_A = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    private static final UUID TENANT_B = UUID.fromString("018f0000-0000-7000-8000-000000000002");
    private static final String USER = "forge_channel_test";
    private static final String PASSWORD = "forge_channel_test";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16")
            .withDatabaseName("forge")
            .withUsername("forge_admin")
            .withPassword("forge_admin")
            .withInitScript("db/test/init-channel.sql");

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), USER, PASSWORD)
                .schemas("ch")
                .defaultSchema("ch")
                .locations("classpath:db/migration/ch")
                .createSchemas(false)
                .load()
                .migrate();
    }

    @Test
    void eventIdAndExternalMessageIdAreIdempotent() throws SQLException {
        UUID appId = insertApp(TENANT_A);
        try (Connection connection = connection(TENANT_A)) {
            assertThat(insertEvent(connection, TENANT_A, appId, "evt-1", "om-1")).isTrue();
            assertThat(insertEvent(connection, TENANT_A, appId, "evt-1", "om-2")).isFalse();
            assertThatThrownBy(() -> insertNewEventIdSameMessage(connection, TENANT_A, appId,
                    "evt-2", "om-1")).isInstanceOf(SQLException.class);
        }
    }

    @Test
    void nonceDedupeKeyIsUniquePerApp() throws SQLException {
        UUID appId = insertApp(TENANT_A);
        try (Connection connection = connection(TENANT_A)) {
            assertThat(claimNonce(connection, TENANT_A, appId, "nonce:abc")).isTrue();
            assertThat(claimNonce(connection, TENANT_A, appId, "nonce:abc")).isFalse();
        }
    }

    @Test
    void channelAppIsInvisibleAcrossTenants() throws SQLException {
        insertApp(TENANT_A);
        try (Connection connection = connection(TENANT_B);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT count(*) FROM ch.channel_app")) {
            resultSet.next();
            assertThat(resultSet.getInt(1)).isZero();
        }
    }

    private UUID insertApp(UUID tenantId) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection connection = connection(tenantId);
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO ch.channel_app (id, tenant_id, channel_type, account_key, name,
                                                 app_id, status, config)
                     VALUES (?, ?, 'feishu', 'feishu', '测试应用', 'cli_test123456', 'active', '{}'::jsonb)
                     """)) {
            statement.setObject(1, id);
            statement.setObject(2, tenantId);
            statement.executeUpdate();
            connection.commit();
        }
        return id;
    }

    private boolean insertEvent(Connection connection, UUID tenantId, UUID appId, String eventId,
                                String messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO ch.feishu_event
                    (id, tenant_id, channel_app_id, event_id, event_type, external_message_id, status)
                VALUES (?, ?, ?, ?, 'im.message.receive_v1', ?, 'received')
                ON CONFLICT (tenant_id, channel_app_id, event_id) DO NOTHING
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, tenantId);
            statement.setObject(3, appId);
            statement.setString(4, eventId);
            statement.setString(5, messageId);
            return statement.executeUpdate() > 0;
        }
    }

    private int insertNewEventIdSameMessage(Connection connection, UUID tenantId, UUID appId,
                                            String eventId, String messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO ch.feishu_event
                    (id, tenant_id, channel_app_id, event_id, event_type, external_message_id, status)
                VALUES (?, ?, ?, ?, 'im.message.receive_v1', ?, 'received')
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, tenantId);
            statement.setObject(3, appId);
            statement.setString(4, eventId);
            statement.setString(5, messageId);
            return statement.executeUpdate();
        }
    }

    private boolean claimNonce(Connection connection, UUID tenantId, UUID appId, String key)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO ch.callback_dedupe (tenant_id, channel_app_id, dedupe_key, expires_at)
                VALUES (?, ?, ?, now() + interval '10 minutes')
                ON CONFLICT (tenant_id, channel_app_id, dedupe_key) DO NOTHING
                """)) {
            statement.setObject(1, tenantId);
            statement.setObject(2, appId);
            statement.setString(3, key);
            return statement.executeUpdate() > 0;
        }
    }

    private Connection connection(UUID tenantId) throws SQLException {
        Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), USER, PASSWORD);
        connection.setAutoCommit(false);
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('forge.tenant_id', ?, true)")) {
            statement.setString(1, tenantId.toString());
            statement.execute();
        }
        return connection;
    }
}
