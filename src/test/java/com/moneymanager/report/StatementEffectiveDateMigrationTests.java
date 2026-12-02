package com.moneymanager.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class StatementEffectiveDateMigrationTests {
    @Test
    void backfillsOnlyReliableOrdinaryEntryDatesFromVersionSnapshots() throws Exception {
        String url = System.getProperty("statement.migration.url", "jdbc:h2:mem:statement_migration_"
                + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        String username = System.getProperty("statement.migration.username", "sa");
        String password = System.getProperty("statement.migration.password", "");
        try (var connection = DriverManager.getConnection(url, username, password)) {
            var source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).target("19").load().migrate();
            try (Statement sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (101, '+919876543210', 'hash', true, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                sql.executeUpdate("INSERT INTO accounts (id, user_id, name, name_key, account_group, account_type, opening_balance, "
                        + "status, created_at, updated_at) VALUES (201, 101, 'Cash', 'cash', 'MONEY', 'CASH', "
                        + "1000.00, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                sql.executeUpdate(transaction(301, "EXPENSE", 1, "POSTED", "2026-12-10"));
                sql.executeUpdate(transaction(302, "EXPENSE", 2, "REVERSED", "2026-12-10"));
                sql.executeUpdate(transaction(303, "EXPENSE", 1, "POSTED", "2027-01-10"));
                sql.executeUpdate(transaction(304, "REPAYMENT_MADE", 0, "POSTED", "2026-12-20"));
                sql.executeUpdate(transaction(305, "ON_BEHALF", 0, "POSTED", "2026-12-21"));
                sql.executeUpdate(transaction(306, "EXPENSE", 1, "POSTED", "2027-01-11"));
                sql.executeUpdate(revision(301, 0, "{\"transactionDate\":\"2026-11-10\"}"));
                sql.executeUpdate(revision(302, 0, "{\"transactionDate\":\"2026-11-10\"}"));
                sql.executeUpdate(revision(302, 1, "{\"transactionDate\":\"2026-12-10\"}"));
                sql.executeUpdate(revision(303, 0, "not-json"));
                sql.executeUpdate(entry(1, 301, 0, "POST", "NULL"));
                sql.executeUpdate(entry(2, 301, 1, "CORRECTION_REVERSAL", "NULL"));
                sql.executeUpdate(entry(3, 301, 1, "CORRECTION_POST", "NULL"));
                sql.executeUpdate(entry(4, 302, 0, "POST", "NULL"));
                sql.executeUpdate(entry(5, 302, 1, "CORRECTION_REVERSAL", "NULL"));
                sql.executeUpdate(entry(6, 302, 1, "CORRECTION_POST", "NULL"));
                sql.executeUpdate(entry(7, 302, 2, "REVERSAL", "NULL"));
                sql.executeUpdate(entry(8, 303, 0, "POST", "NULL"));
                sql.executeUpdate(entry(9, 303, 1, "CORRECTION_REVERSAL", "NULL"));
                sql.executeUpdate(entry(10, 303, 1, "CORRECTION_POST", "NULL"));
                sql.executeUpdate(entry(11, 304, 0, "POST", "NULL"));
                sql.executeUpdate(entry(12, 305, 0, "POST", "NULL"));
                sql.executeUpdate(entry(13, 304, 1, "REVERSAL", "DATE '2026-12-19'"));
                sql.executeUpdate(entry(14, 306, 0, "POST", "NULL"));
                sql.executeUpdate(entry(15, 306, 1, "CORRECTION_REVERSAL", "NULL"));
                Flyway.configure().dataSource(source).load().migrate();
                assertDate(sql, 1, "2026-11-10");
                assertDate(sql, 2, "2026-11-10");
                assertDate(sql, 3, "2026-12-10");
                assertDate(sql, 4, "2026-11-10");
                assertDate(sql, 5, "2026-11-10");
                assertDate(sql, 6, "2026-12-10");
                assertDate(sql, 7, "2026-12-10");
                assertDate(sql, 8, null);
                assertDate(sql, 9, null);
                assertDate(sql, 10, "2027-01-10");
                assertDate(sql, 11, "2026-12-20");
                assertDate(sql, 12, null);
                assertDate(sql, 13, "2026-12-19");
                assertDate(sql, 14, null);
                assertDate(sql, 15, null);
            }
        }
    }

    private static String transaction(long id, String type, int revision, String status, String date) {
        return "INSERT INTO financial_transactions (id, user_id, type, amount, transaction_date, source_account_id, "
                + "status, idempotency_key, revision, created_at, updated_at) VALUES (" + id + ", 101, '" + type
                + "', 100.00, DATE '" + date + "', 201, '" + status + "', 'test-" + id + "', " + revision
                + ", CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)";
    }

    private static String revision(long transactionId, int revision, String snapshot) {
        return "INSERT INTO transaction_revisions (user_id, transaction_id, revision, snapshot, created_at) VALUES "
                + "(101, " + transactionId + ", " + revision + ", '" + snapshot + "', CURRENT_TIMESTAMP)";
    }

    private static String entry(long id, long transactionId, int revision, String kind, String date) {
        return "INSERT INTO account_entries (id, user_id, transaction_id, account_id, signed_amount, revision, "
                + "entry_kind, effective_date, created_at) VALUES (" + id + ", 101, " + transactionId
                + ", 201, 10.00, " + revision + ", '" + kind + "', " + date + ", CURRENT_TIMESTAMP)";
    }

    private static void assertDate(Statement sql, long id, String expected) throws Exception {
        try (ResultSet result = sql.executeQuery("SELECT effective_date FROM account_entries WHERE id = " + id)) {
            assertThat(result.next()).isTrue();
            var actual = result.getDate(1);
            assertThat(actual == null ? null : actual.toLocalDate()).isEqualTo(expected == null ? null : LocalDate.parse(expected));
        }
    }
}
