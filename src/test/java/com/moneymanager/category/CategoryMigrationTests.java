package com.moneymanager.category;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class CategoryMigrationTests {
    @Test
    void existingCategoriesArePreservedAndBackfilled() throws Exception {
        String url = "jdbc:h2:mem:category_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("4").load().migrate();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                    + "VALUES (1, '+919876543210', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00')");
            statement.executeUpdate("INSERT INTO categories (id, user_id, name, type, created_at) "
                    + "VALUES (1, 1, 'Existing', 'EXPENSE', TIMESTAMP '2024-02-01 12:34:56')");
        }
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT name, type, status, created_at, updated_at FROM categories WHERE id = 1")) {
            assertThat(result.next()).isTrue();
            assertThat(result.getString("name")).isEqualTo("Existing");
            assertThat(result.getString("type")).isEqualTo("EXPENSE");
            assertThat(result.getString("status")).isEqualTo("ACTIVE");
            assertThat(result.getTimestamp("updated_at")).isEqualTo(result.getTimestamp("created_at"));
            assertThat(result.next()).isFalse();
        }
    }
}