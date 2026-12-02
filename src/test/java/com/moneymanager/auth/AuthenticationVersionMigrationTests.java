package com.moneymanager.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class AuthenticationVersionMigrationTests {
    @Test
    void preservesExistingUserAndAccountWhenUpgradingFromV18() throws Exception {
        String url = System.getProperty("auth.migration.url", "jdbc:h2:mem:auth_migration_"
                + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        String username = System.getProperty("auth.migration.username", "sa");
        String password = System.getProperty("auth.migration.password", "");
        try (var connection = DriverManager.getConnection(url, username, password)) {
            var source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).target("18").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (101, '+919876543210', 'hash', true, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                sql.executeUpdate("INSERT INTO accounts (id, user_id, name, name_key, account_group, account_type, "
                        + "opening_balance, status, created_at, updated_at) VALUES (201, 101, 'Cash', 'cash', "
                        + "'MONEY', 'CASH', 1234.56, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                Flyway.configure().dataSource(source).load().migrate();
                try (var result = sql.executeQuery("SELECT u.authentication_version, u.mobile_number, a.id, a.opening_balance "
                        + "FROM users u JOIN accounts a ON a.user_id = u.id WHERE u.id = 101")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getLong(1)).isZero();
                    assertThat(result.getString(2)).isEqualTo("+919876543210");
                    assertThat(result.getLong(3)).isEqualTo(201);
                    assertThat(result.getBigDecimal(4)).isEqualByComparingTo("1234.56");
                }
                assertThatThrownBy(() -> sql.executeUpdate("UPDATE users SET authentication_version = -1 WHERE id = 101"))
                        .isInstanceOf(SQLException.class);
            }
        }
    }
}
