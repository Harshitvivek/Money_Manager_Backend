package com.moneymanager.group;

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

/**
 * Verifies V13's database-level guarantees for shared expenses. Run against MySQL with
 * -Dpersonal.migration.url/username/password pointing at a disposable empty database; Flyway {@code clean} drops its
 * objects, so never point it at real data.
 */
class GroupExpenseMigrationTests {
    private static final String TS = "TIMESTAMP '2024-01-01 10:00:00'";

    @Test
    void enforcesGroupScopedAppendOnlyExpenseConstraints() throws Exception {
        String defaultUrl = "jdbc:h2:mem:group_expense_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String url = System.getProperty("personal.migration.url", defaultUrl);
        String username = System.getProperty("personal.migration.username", "sa");
        String password = System.getProperty("personal.migration.password", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            SingleConnectionDataSource source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            try {
                Flyway.configure().dataSource(source).load().migrate();
                verify(connection);
            } finally {
                Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            }
        }
    }

    private void verify(Connection connection) throws Exception {
        try (Statement sql = connection.createStatement()) {
            for (int id = 1; id <= 3; id++) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (" + id + ", '+91987654321" + id + "', 'hash', true, 'ACTIVE', " + TS + ", " + TS + ")");
                sql.executeUpdate("INSERT INTO group_identities (user_id, username, user_code, group_user_ref, activated_at) "
                        + "VALUES (" + id + ", 'user" + id + "', 'U0123456789ABCDEFGHJKMNPQR" + id + "', "
                        + "'gu_0123456789ABCDEFGHJKMNPQR" + id + "', CURRENT_TIMESTAMP)");
            }
            sql.executeUpdate(group(1, 1));
            sql.executeUpdate(group(2, 3));
            sql.executeUpdate(membership(10, 1, 1, "OWNER", "1"));
            sql.executeUpdate(membership(11, 1, 2, "MEMBER", "NULL"));
            sql.executeUpdate(membership(20, 2, 3, "OWNER", "1"));
            sql.executeUpdate("INSERT INTO group_categories (id, group_id, name, name_key, status, revision, "
                    + "created_by_membership_id, created_at, updated_at) VALUES (5, 2, 'Fuel', '" + "a".repeat(64)
                    + "', 'ACTIVE', 0, 20, " + TS + ", " + TS + ")");

            // Heads: positive amount, known split, author and category from the same group.
            assertThatThrownBy(() -> sql.executeUpdate(expense(100, 1, 10, "0.00", "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(expense(100, 1, 20, "10.00", "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(expense(100, 1, 10, "10.00", "5"))).isInstanceOf(SQLException.class);
            sql.executeUpdate(expense(100, 1, 10, "10.00", "NULL"));

            // Revisions are unique per expense and keep category id/name together.
            assertThatThrownBy(() -> sql.executeUpdate(revision(100, 0, "NULL", "'Food'"))).isInstanceOf(SQLException.class);
            sql.executeUpdate(revision(100, 0, "NULL", "NULL"));
            assertThatThrownBy(() -> sql.executeUpdate(revision(100, 0, "NULL", "NULL"))).isInstanceOf(SQLException.class);

            // Allocations: non-negative, percentage 0..100, one per member and revision, member in the same group.
            sql.executeUpdate(allocation(200, 100, 0, 10, "5.00", "NULL"));
            sql.executeUpdate(allocation(201, 100, 0, 11, "5.00", "NULL"));
            assertThatThrownBy(() -> sql.executeUpdate(allocation(202, 100, 0, 11, "1.00", "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(allocation(202, 100, 0, 20, "1.00", "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(allocation(202, 100, 1, 10, "1.00", "NULL"))).isInstanceOf(SQLException.class);
            sql.executeUpdate(revision(100, 1, "NULL", "NULL"));
            // V15: CREATED only at revision 0; corrections/reversals need a reason and a matching status.
            assertThatThrownBy(() -> sql.executeUpdate(revision(100, 2, "CREATED", "POSTED", "NULL", "NULL", "NULL")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(revision(100, 2, "CORRECTED", "POSTED", "NULL", "NULL", "NULL")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(revision(100, 2, "REVERSED", "POSTED", "'Undo'", "NULL", "NULL")))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(revision(100, 2, "REVERSED", "REVERSED", "'Undo'", "NULL", "NULL"));
            assertThatThrownBy(() -> sql.executeUpdate(allocation(202, 100, 1, 10, "-0.01", "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(allocation(202, 100, 1, 10, "1.00", "100.0001"))).isInstanceOf(SQLException.class);

            // Positions are canonical pairs inside one group.
            assertThatThrownBy(() -> sql.executeUpdate(position(300, 1, 11, 10))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(position(300, 1, 10, 20))).isInstanceOf(SQLException.class);
            sql.executeUpdate(position(300, 1, 10, 11));
            assertThatThrownBy(() -> sql.executeUpdate(position(301, 1, 10, 11))).isInstanceOf(SQLException.class);

            // Events: positive, distinct parties, tied to an allocation of the same expense revision, one per position
            // revision and one per source share.
            assertThatThrownBy(() -> sql.executeUpdate(event(400, 300, 1, 100, 0, "NULL", 11, 10, "5.00")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(400, 300, 1, 100, 1, "201", 11, 10, "5.00")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(400, 300, 1, 100, 0, "201", 11, 11, "5.00")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(400, 300, 1, 100, 0, "201", 11, 10, "0.00")))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(event(400, 300, 1, 100, 0, "201", 11, 10, "5.00"));
            assertThatThrownBy(() -> sql.executeUpdate(event(401, 300, 1, 100, 0, "200", 10, 11, "5.00")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(401, 300, 2, 100, 0, "201", 11, 10, "5.00")))
                    .isInstanceOf(SQLException.class);
            try (ResultSet result = sql.executeQuery("SELECT COUNT(*) FROM group_financial_events")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(1);
            }
        }
    }

    private static String group(long id, long creator) {
        return "INSERT INTO expense_groups (id, name, group_type, currency, status, revision, created_by_user_id, "
                + "created_at, updated_at) VALUES (" + id + ", 'Trip', 'SHARED_EXPENSES', 'INR', 'ACTIVE', 0, " + creator
                + ", " + TS + ", " + TS + ")";
    }

    private static String membership(long id, long group, long user, String role, String guard) {
        return "INSERT INTO group_memberships (id, group_id, user_id, role, status, owner_guard, revision, first_joined_at, "
                + "joined_at) VALUES (" + id + ", " + group + ", " + user + ", '" + role + "', 'ACTIVE', " + guard
                + ", 0, " + TS + ", " + TS + ")";
    }

    private static String expense(long id, long group, long author, String amount, String category) {
        return "INSERT INTO group_expenses (id, group_id, author_membership_id, status, revision, amount, transaction_date, "
                + "description, group_category_id, split_method, created_at, updated_at) VALUES (" + id + ", " + group + ", "
                + author + ", 'POSTED', 0, " + amount + ", DATE '2024-01-01', 'Dinner', " + category + ", 'EQUAL', "
                + TS + ", " + TS + ")";
    }

    private static String revision(long expense, long revision, String category, String categoryName) {
        return revision(expense, revision, revision == 0 ? "CREATED" : "CORRECTED", "POSTED",
                revision == 0 ? "NULL" : "'Fix'", category, categoryName);
    }

    private static String revision(long expense, long revision, String kind, String status, String reason,
                                   String category, String categoryName) {
        return "INSERT INTO group_expense_revisions (expense_id, group_id, revision, change_kind, status, "
                + "author_membership_id, actor_membership_id, amount, transaction_date, description, group_category_id, "
                + "category_name, split_method, reason, created_at) VALUES (" + expense + ", 1, " + revision + ", '"
                + kind + "', '" + status + "', 10, 10, 10.00, DATE '2024-01-01', 'Dinner', " + category + ", "
                + categoryName + ", 'EQUAL', " + reason + ", " + TS + ")";
    }

    private static String allocation(long id, long expense, long revision, long member, String amount, String percentage) {
        return "INSERT INTO group_expense_allocations (id, expense_id, group_id, revision, membership_id, amount, percentage) "
                + "VALUES (" + id + ", " + expense + ", 1, " + revision + ", " + member + ", " + amount + ", " + percentage + ")";
    }

    private static String position(long id, long group, long lower, long higher) {
        return "INSERT INTO group_positions (id, group_id, kind, lower_membership_id, higher_membership_id, revision, "
                + "created_at, updated_at) VALUES (" + id + ", " + group + ", 'SHARED_PAIR', " + lower + ", " + higher
                + ", 1, " + TS + ", " + TS + ")";
    }

    private static String event(long id, long position, long positionRevision, long expense, long expenseRevision,
                                String allocation, long debtor, long creditor, String amount) {
        return "INSERT INTO group_financial_events (id, group_id, position_id, position_revision, event_type, expense_id, "
                + "expense_revision, allocation_id, debtor_membership_id, creditor_membership_id, amount, created_at) VALUES ("
                + id + ", 1, " + position + ", " + positionRevision + ", 'EXPENSE_SHARE', " + expense + ", " + expenseRevision
                + ", " + allocation + ", " + debtor + ", " + creditor + ", " + amount + ", " + TS + ")";
    }
}
