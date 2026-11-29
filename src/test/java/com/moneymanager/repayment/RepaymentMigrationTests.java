package com.moneymanager.repayment;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class RepaymentMigrationTests {
    @Test
    void upgradesExistingLoanWithoutChangingItsLedger() throws Exception {
        String defaultUrl = "jdbc:h2:mem:repayment_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String url = System.getProperty("repayment.migration.url", defaultUrl);
        String username = System.getProperty("repayment.migration.username", "sa");
        String password = System.getProperty("repayment.migration.password", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            SingleConnectionDataSource source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).target("6").load().migrate();
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (1, '+919876543210', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00')");
                statement.executeUpdate("INSERT INTO accounts (id, user_id, name, name_key, account_group, account_type, opening_balance, status, created_at, updated_at) "
                        + "VALUES (1, 1, 'Bank', 'a', 'MONEY', 'BANK', 100, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP), "
                        + "(2, 1, 'Person', 'b', 'PERSON', NULL, 0, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                statement.executeUpdate("INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, source_account_id, person_account_id, status, idempotency_key, revision, created_at, updated_at) "
                        + "VALUES (1, 1, 'LEND', 20, DATE '2026-01-01', 1, 2, 'POSTED', 'loan', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                statement.executeUpdate("INSERT INTO account_entries (user_id, transaction_id, account_id, signed_amount, revision, entry_kind, created_at) "
                        + "VALUES (1, 1, 1, -20, 0, 'POST', CURRENT_TIMESTAMP), (1, 1, 2, 20, 0, 'POST', CURRENT_TIMESTAMP)");
            }
            Flyway.configure().dataSource(source).load().migrate();
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT type, amount, (SELECT COUNT(*) FROM account_entries WHERE transaction_id = 1) AS entries FROM financial_transactions WHERE id = 1")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("type")).isEqualTo("LEND");
                assertThat(result.getBigDecimal("amount")).isEqualByComparingTo("20");
                assertThat(result.getInt("entries")).isEqualTo(2);
            }
        }
    }
}