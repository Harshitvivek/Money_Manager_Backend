package com.moneymanager.personal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Run against MySQL with -Dpersonal.migration.url/username/password pointing at a disposable empty database. */
class PersonalOperationMigrationTests {
    @Test
    void upgradesPopulatedV7LedgerWithoutChangingHistory() throws Exception {
        String defaultUrl = "jdbc:h2:mem:personal_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String url = System.getProperty("personal.migration.url", defaultUrl);
        String username = System.getProperty("personal.migration.username", "sa");
        String password = System.getProperty("personal.migration.password", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            SingleConnectionDataSource source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).target("7").load().migrate();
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
                statement.executeUpdate("INSERT INTO financial_write_requests (user_id, key_hash, payload_hash, response_body, created_at) "
                        + "VALUES (1, 'legacy-key-hash', 'legacy-payload-hash', '{}', CURRENT_TIMESTAMP)");
            }
            Flyway.configure().dataSource(source).load().migrate();
            try (Statement statement = connection.createStatement()) {
                try (ResultSet result = statement.executeQuery("SELECT type, amount, (SELECT COUNT(*) FROM account_entries "
                        + "WHERE transaction_id = 1 AND effective_date = DATE '2026-01-01') AS entries, "
                        + "(SELECT SUM(signed_amount) FROM account_entries WHERE account_id = 1) AS bank FROM financial_transactions WHERE id = 1")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString("type")).isEqualTo("LEND");
                    assertThat(result.getBigDecimal("amount")).isEqualByComparingTo("20");
                    assertThat(result.getInt("entries")).isEqualTo(2);
                    assertThat(result.getBigDecimal("bank")).isEqualByComparingTo("-20");
                }
                try (ResultSet result = statement.executeQuery("SELECT format_version, operation_name, response_status FROM financial_write_requests")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getInt("format_version")).isZero();
                    assertThat(result.getString("operation_name")).isNull();
                    assertThat(result.getObject("response_status")).isNull();
                }
                statement.executeUpdate("INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, person_account_id, status, idempotency_key, revision, created_at, updated_at) "
                        + "VALUES (2, 1, 'ON_BEHALF', 10, DATE '2026-01-02', 2, 'POSTED', 'pob', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO financial_write_requests "
                        + "(user_id, key_hash, payload_hash, response_body, created_at, format_version) "
                        + "VALUES (1, 'bad-format', 'p', '{}', CURRENT_TIMESTAMP, 1)")).isInstanceOf(SQLException.class);
                statement.executeUpdate("INSERT INTO personal_operations (id, user_id, transaction_id, kind, status, revision, transaction_date, paid_amount, own_expense_amount, created_at, updated_at) "
                        + "VALUES (1, 1, 2, 'OTHER_PAID_FOR_ME', 'POSTED', 0, DATE '2026-01-02', 10, 10, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_operations (id, user_id, transaction_id, kind, status, revision, transaction_date, paid_amount, own_expense_amount, created_at, updated_at) "
                        + "VALUES (2, 1, 2, 'OTHER_PAID_FOR_ME', 'POSTED', 0, DATE '2026-01-02', 10, 10, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)"))
                        .isInstanceOf(SQLException.class);
                statement.executeUpdate("INSERT INTO personal_debt_origins (id, user_id, operation_id, person_account_id, origin_direction, position_revision, created_at, updated_at) "
                        + "VALUES (1, 1, 1, 2, 'PAYABLE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                statement.executeUpdate("INSERT INTO personal_debt_events (user_id, origin_id, operation_id, operation_revision, transaction_id, event_kind, signed_amount, position_revision, effective_date, created_at) "
                        + "VALUES (1, 1, 1, 0, 2, 'ORIGIN', -10, 0, DATE '2026-01-02', CURRENT_TIMESTAMP)");
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_debt_events (user_id, origin_id, operation_id, operation_revision, transaction_id, event_kind, signed_amount, position_revision, effective_date, created_at) "
                        + "VALUES (1, 1, 1, 0, 2, 'ORIGIN', -10, 0, DATE '2026-01-02', CURRENT_TIMESTAMP)")).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_operation_revisions (user_id, operation_id, revision, change_kind, after_snapshot, reason, actor_user_id, created_at) "
                        + "VALUES (1, 1, 0, 'CREATE', '{}', 'not allowed', 1, CURRENT_TIMESTAMP)")).isInstanceOf(SQLException.class);

                statement.executeUpdate("INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, source_account_id, person_account_id, status, idempotency_key, revision, created_at, updated_at) "
                        + "VALUES (3, 1, 'DEBT_PAYMENT', 4, DATE '2026-01-03', 1, 2, 'POSTED', 'debt-payment', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                statement.executeUpdate("INSERT INTO personal_debt_events (id, user_id, origin_id, operation_id, operation_revision, transaction_id, event_kind, signed_amount, position_revision, effective_date, created_at) "
                        + "VALUES (10, 1, 1, 1, 0, 3, 'PAYMENT', 4, 1, DATE '2026-01-03', CURRENT_TIMESTAMP)");
                statement.executeUpdate("INSERT INTO personal_debt_payments (user_id, origin_id, event_id, transaction_id, money_account_id, direction, amount, transaction_date, position_revision, created_at) "
                        + "VALUES (1, 1, 10, 3, 1, 'MADE', 4, DATE '2026-01-03', 1, CURRENT_TIMESTAMP)");
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_debt_payments (user_id, origin_id, event_id, transaction_id, money_account_id, direction, amount, transaction_date, position_revision, created_at) "
                        + "VALUES (1, 1, 10, 3, 1, 'MADE', 4, DATE '2026-01-03', 1, CURRENT_TIMESTAMP)")).isInstanceOf(SQLException.class);
                for (int id = 5; id <= 7; id++) {
                    statement.executeUpdate("INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, source_account_id, person_account_id, status, idempotency_key, revision, created_at, updated_at) "
                            + "VALUES (" + id + ", 1, 'DEBT_PAYMENT', 1, DATE '2026-01-03', 1, 2, 'POSTED', 'debt-payment-" + id + "', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                    statement.executeUpdate("INSERT INTO personal_debt_events (id, user_id, origin_id, operation_id, operation_revision, transaction_id, event_kind, signed_amount, position_revision, effective_date, created_at) "
                            + "VALUES (" + (id + 10) + ", 1, 1, 1, 0, " + id + ", 'PAYMENT', 1, " + id + ", DATE '2026-01-03', CURRENT_TIMESTAMP)");
                }
                for (String invalid : new String[] {
                        "(1, 1, 15, 5, 1, 'GIFT', 1, DATE '2026-01-03', 5, CURRENT_TIMESTAMP)",
                        "(1, 1, 16, 6, 1, 'MADE', 0, DATE '2026-01-03', 6, CURRENT_TIMESTAMP)",
                        "(1, 1, 17, 7, 1, 'MADE', 1, DATE '2026-01-03', 0, CURRENT_TIMESTAMP)"}) {
                    assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_debt_payments (user_id, origin_id, event_id, transaction_id, money_account_id, direction, amount, transaction_date, position_revision, created_at) VALUES "
                            + invalid)).isInstanceOf(SQLException.class);
                }
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO personal_debt_events (user_id, origin_id, operation_id, operation_revision, transaction_id, event_kind, signed_amount, position_revision, effective_date, created_at) "
                        + "VALUES (1, 1, 1, 0, 3, 'FORGIVEN', 4, 2, DATE '2026-01-03', CURRENT_TIMESTAMP)")).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, status, idempotency_key, revision, created_at, updated_at) "
                        + "VALUES (4, 1, 'SALARY', 4, DATE '2026-01-03', 'POSTED', 'bad-type', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")).isInstanceOf(SQLException.class);
            }
        }
    }
}
