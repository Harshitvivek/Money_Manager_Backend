package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class ReconciliationIndexMigrationTests {
    @Test
    void upgradesPopulatedBacklogWithoutChangingItsHistoryOrUniqueness() throws Exception {
        String url = System.getProperty("reconciliation.migration.url", "jdbc:h2:mem:reconciliation_migration_"
                + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        String username = System.getProperty("reconciliation.migration.username", "sa");
        String password = System.getProperty("reconciliation.migration.password", "");
        try (var connection = DriverManager.getConnection(url, username, password)) {
            var source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).target("20").load().migrate();
            try (var sql = connection.createStatement()) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, "
                        + "created_at, updated_at) VALUES (101, '+919876543210', 'hash', true, 'ACTIVE', "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                sql.executeUpdate("INSERT INTO group_identities (user_id, username, user_code, group_user_ref, activated_at) "
                        + "VALUES (101, 'alice', 'U00000000000000000000000000', "
                        + "'gu_00000000000000000000000000', CURRENT_TIMESTAMP)");
                sql.executeUpdate("INSERT INTO expense_groups (id, name, group_type, currency, status, revision, "
                        + "created_by_user_id, created_at, updated_at) VALUES (201, 'Trip', 'SHARED_EXPENSES', "
                        + "'INR', 'ACTIVE', 0, 101, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
                String values = "(101, 201, 'EXPENSE', 301, ?, 'EXPENSE_REVISION', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)";
                try (var insert = connection.prepareStatement("INSERT INTO personal_group_reconciliation_items "
                        + "(user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at) "
                        + "VALUES " + values)) {
                    insert.setInt(1, 0);
                    insert.setString(2, "ACCEPTED");
                    insert.executeUpdate();
                    insert.setInt(1, 1);
                    insert.setString(2, "REVIEW_REQUIRED");
                    insert.executeUpdate();
                }
                Flyway.configure().dataSource(source).load().migrate();
                try (var rows = sql.executeQuery("SELECT source_revision, status FROM personal_group_reconciliation_items "
                        + "WHERE user_id=101 AND source_id=301 ORDER BY source_revision")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong(1)).isZero();
                    assertThat(rows.getString(2)).isEqualTo("ACCEPTED");
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong(1)).isEqualTo(1);
                    assertThat(rows.getString(2)).isEqualTo("REVIEW_REQUIRED");
                    assertThat(rows.next()).isFalse();
                }
                assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO personal_group_reconciliation_items "
                        + "(user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at) "
                        + "VALUES (101, 201, 'EXPENSE', 301, 1, 'EXPENSE_REVISION', 'AVAILABLE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)"))
                        .isInstanceOf(SQLException.class);
                boolean indexFound = false;
                try (var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null,
                        "PERSONAL_GROUP_RECONCILIATION_ITEMS", false, false)) {
                    while (indexes.next()) {
                        if ("idx_personal_group_reconciliation_source_revision"
                                .equalsIgnoreCase(indexes.getString("INDEX_NAME"))) indexFound = true;
                    }
                }
                if (!indexFound) {
                    try (var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null,
                            "personal_group_reconciliation_items", false, false)) {
                        while (indexes.next()) {
                            if ("idx_personal_group_reconciliation_source_revision"
                                    .equalsIgnoreCase(indexes.getString("INDEX_NAME"))) indexFound = true;
                        }
                    }
                }
                assertThat(indexFound).isTrue();
            }
        }
    }
}
