package com.forge.api.tenant;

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
 * 越权回归用例（docs 02 文档第 2.3 节）：连接池复用、缺少租户、跨租户读写。
 * 需要 Docker；默认被 surefire 的 excludedGroups=integration 跳过。
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class TenantIsolationIT {

    private static final UUID TENANT_A = UUID.fromString("018f0000-0000-7000-8000-00000000000a");
    private static final UUID TENANT_B = UUID.fromString("018f0000-0000-7000-8000-00000000000b");
    private static final String USER = "forge_test";
    private static final String PASSWORD = "forge_test";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16")
            .withDatabaseName("forge")
            .withUsername("forge_admin")
            .withPassword("forge_admin")
            .withInitScript("db/test/init-test.sql");

    @BeforeAll
    static void migrate() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), USER, PASSWORD)
                .schemas("cp", "audit")
                .defaultSchema("cp")
                .locations("classpath:db/migration/cp", "classpath:db/migration/audit")
                .createSchemas(false)
                .load()
                .migrate();
    }

    @Test
    void rowsAreInvisibleWithoutTenantContext() throws SQLException {
        insertTenant(TENANT_A, "tenant-a");

        try (Connection connection = connection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT count(*) FROM cp.tenant")) {
            resultSet.next();
            assertThat(resultSet.getInt(1)).isZero();
        }
    }

    @Test
    void rowsAreScopedToCurrentTenant() throws SQLException {
        insertTenant(TENANT_A, "tenant-a");
        insertTenant(TENANT_B, "tenant-b");

        assertThat(countTenants(TENANT_A)).isEqualTo(1);
        assertThat(countTenants(TENANT_B)).isEqualTo(1);
        assertThat(countTenants(UUID.fromString("018f0000-0000-7000-8000-00000000000c"))).isZero();
    }

    @Test
    void insertWithMismatchedTenantIsRejected() throws SQLException {
        insertTenant(TENANT_A, "tenant-a");

        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            setTenant(connection, TENANT_A);
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO cp.tenant (id, code, name) VALUES (?, ?, ?)")) {
                statement.setObject(1, TENANT_B);
                statement.setString(2, "tenant-b");
                statement.setString(3, "B");
                assertThatThrownBy(statement::execute)
                        .isInstanceOf(SQLException.class);
            }
            connection.rollback();
        }
    }

    private int countTenants(UUID tenantId) throws SQLException {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            setTenant(connection, tenantId);
            try (Statement statement = connection.createStatement();
                 ResultSet resultSet = statement.executeQuery("SELECT count(*) FROM cp.tenant")) {
                resultSet.next();
                int count = resultSet.getInt(1);
                connection.commit();
                return count;
            }
        }
    }

    private void insertTenant(UUID tenantId, String code) throws SQLException {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            setTenant(connection, tenantId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO cp.tenant (id, code, name) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING")) {
                statement.setObject(1, tenantId);
                statement.setString(2, code);
                statement.setString(3, code);
                statement.executeUpdate();
            }
            connection.commit();
        }
    }

    private void setTenant(Connection connection, UUID tenantId) throws SQLException {
        try (PreparedStatement statement =
                     connection.prepareStatement("SELECT set_config('forge.tenant_id', ?, true)")) {
            statement.setString(1, tenantId.toString());
            statement.execute();
        }
    }

    private Connection connection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), USER, PASSWORD);
    }
}
