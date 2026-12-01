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
 * Verifies V14's backfill and database-level guarantees for business expenses. Run against MySQL with
 * -Dpersonal.migration.url/username/password pointing at a disposable empty database; Flyway {@code clean} drops its
 * objects, so never point it at real data.
 */
class GroupBusinessExpenseMigrationTests {
    private static final String TS = "TIMESTAMP '2024-01-01 10:00:00'";

    @Test
    void backfillsBusinessEntitiesAndEnforcesClaimConstraints() throws Exception {
        String defaultUrl = "jdbc:h2:mem:group_business_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String url = System.getProperty("personal.migration.url", defaultUrl);
        String username = System.getProperty("personal.migration.username", "sa");
        String password = System.getProperty("personal.migration.password", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            SingleConnectionDataSource source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            try {
                Flyway.configure().dataSource(source).target("13").load().migrate();
                seedBeforeV14(connection);
                Flyway.configure().dataSource(source).load().migrate();
                verify(connection);
            } finally {
                Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            }
        }
    }

    /** Groups and a shared expense that exist before V14 runs. */
    private void seedBeforeV14(Connection connection) throws Exception {
        try (Statement sql = connection.createStatement()) {
            for (int id = 1; id <= 3; id++) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (" + id + ", '+91987654321" + id + "', 'hash', true, 'ACTIVE', " + TS + ", " + TS + ")");
                sql.executeUpdate("INSERT INTO group_identities (user_id, username, user_code, group_user_ref, activated_at) "
                        + "VALUES (" + id + ", 'user" + id + "', 'U0123456789ABCDEFGHJKMNPQR" + id + "', "
                        + "'gu_0123456789ABCDEFGHJKMNPQR" + id + "', CURRENT_TIMESTAMP)");
            }
            sql.executeUpdate(group(1, "SHARED_EXPENSES", 1));
            sql.executeUpdate(group(2, "BUSINESS_EXPENSES", 1));
            sql.executeUpdate(group(3, "BUSINESS_EXPENSES", 3));
            sql.executeUpdate(membership(10, 1, 1, "OWNER", "1"));
            sql.executeUpdate(membership(20, 2, 1, "OWNER", "1"));
            sql.executeUpdate(membership(21, 2, 2, "MEMBER", "NULL"));
            sql.executeUpdate(membership(30, 3, 3, "OWNER", "1"));
            sql.executeUpdate("INSERT INTO group_expenses (id, group_id, author_membership_id, status, revision, amount, "
                    + "transaction_date, description, split_method, created_at, updated_at) VALUES (100, 1, 10, 'POSTED', 0, "
                    + "10.00, DATE '2024-01-01', 'Dinner', 'EQUAL', " + TS + ", " + TS + ")");
        }
    }

    private void verify(Connection connection) throws Exception {
        try (Statement sql = connection.createStatement()) {
            // Exactly one entity per existing business group; shared groups get none. Old expenses become SHARED.
            assertThat(longValue(sql, "SELECT COUNT(*) FROM group_business_entities")).isEqualTo(2);
            assertThat(longValue(sql, "SELECT COUNT(*) FROM group_business_entities WHERE group_id = 1")).isZero();
            assertThat(longValue(sql, "SELECT COUNT(*) FROM group_expenses WHERE id = 100 AND expense_kind = 'SHARED'"))
                    .isEqualTo(1);
            long entity = longValue(sql, "SELECT id FROM group_business_entities WHERE group_id = 2");
            long foreignEntity = longValue(sql, "SELECT id FROM group_business_entities WHERE group_id = 3");
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_business_entities (group_id, created_at) "
                    + "VALUES (2, " + TS + ")")).isInstanceOf(SQLException.class);

            // Heads: a business expense has no split, its own group's entity, and the author as claimant.
            assertThatThrownBy(() -> sql.executeUpdate(expense(200, 21, "'EQUAL'", entity, 21)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(expense(200, 21, "NULL", entity, 20)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(expense(200, 21, "NULL", foreignEntity, 21)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_expenses (id, group_id, author_membership_id, "
                    + "status, revision, amount, transaction_date, description, split_method, business_entity_id, "
                    + "created_at, updated_at) VALUES (200, 2, 21, 'POSTED', 0, 10.00, DATE '2024-01-01', 'x', 'EQUAL', "
                    + entity + ", " + TS + ", " + TS + ")")).isInstanceOf(SQLException.class);
            sql.executeUpdate(expense(200, 21, "NULL", entity, 21));
            assertThatThrownBy(() -> sql.executeUpdate(revision(200, 0, entity, 20))).isInstanceOf(SQLException.class);
            sql.executeUpdate(revision(200, 0, entity, 21));

            // Positions: one claim per (entity, employee); no member pair on a claim.
            assertThatThrownBy(() -> sql.executeUpdate(claimPosition(300, entity, "NULL"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(claimPosition(300, entity, "30"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_positions (id, group_id, kind, lower_membership_id, "
                    + "higher_membership_id, business_entity_id, employee_membership_id, revision, created_at, updated_at) "
                    + "VALUES (300, 2, 'BUSINESS_CLAIM', 20, 21, " + entity + ", 21, 1, " + TS + ", " + TS + ")"))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(claimPosition(300, entity, "21"));
            assertThatThrownBy(() -> sql.executeUpdate(claimPosition(301, entity, "21"))).isInstanceOf(SQLException.class);

            // Events: the business on exactly one side, no allocation, same entity as position and revision, once.
            assertThatThrownBy(() -> sql.executeUpdate(event(400, "NULL", "NULL", entity))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(400, "20", "21", entity))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(400, "NULL", "21", foreignEntity)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_financial_events (id, group_id, position_id, "
                    + "position_revision, event_type, expense_id, expense_revision, creditor_membership_id, amount, created_at) "
                    + "VALUES (400, 2, 300, 1, 'BUSINESS_CLAIM', 200, 0, 21, 10.00, " + TS + ")"))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(event(400, "NULL", "21", entity));
            assertThatThrownBy(() -> sql.executeUpdate(event(401, "NULL", "21", entity))).isInstanceOf(SQLException.class);
            assertThat(longValue(sql, "SELECT COUNT(*) FROM group_financial_events")).isEqualTo(1);

            // V15: a correction appends one CLAIM_ADJUSTMENT per revision and claim, in either direction.
            sql.executeUpdate("INSERT INTO group_expense_revisions (expense_id, group_id, revision, change_kind, status, "
                    + "author_membership_id, actor_membership_id, amount, transaction_date, description, split_method, "
                    + "expense_kind, business_entity_id, claimant_membership_id, reason, created_at) VALUES (200, 2, 1, "
                    + "'CORRECTED', 'POSTED', 21, 21, 6.00, DATE '2024-01-01', 'Taxi', NULL, 'BUSINESS', " + entity
                    + ", 21, 'Fix', " + TS + ")");
            assertThatThrownBy(() -> sql.executeUpdate(event(402, "CLAIM_ADJUSTMENT", 1, 2, "NULL", "NULL", entity)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(402, "CLAIM_ADJUSTMENT", 1, 2, "20", "21", entity)))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(event(402, "CLAIM_ADJUSTMENT", 1, 2, "21", "NULL", entity));
            assertThatThrownBy(() -> sql.executeUpdate(event(403, "CLAIM_ADJUSTMENT", 1, 3, "NULL", "21", entity)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(event(403, "SHARE_ADJUSTMENT", 1, 3, "21", "NULL", entity)))
                    .isInstanceOf(SQLException.class);
            assertThat(longValue(sql, "SELECT COUNT(*) FROM group_financial_events")).isEqualTo(2);
        }
    }

    private static long longValue(Statement sql, String query) throws SQLException {
        try (ResultSet result = sql.executeQuery(query)) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static String group(long id, String type, long creator) {
        return "INSERT INTO expense_groups (id, name, group_type, currency, status, revision, created_by_user_id, "
                + "created_at, updated_at) VALUES (" + id + ", 'G" + id + "', '" + type + "', 'INR', 'ACTIVE', 0, " + creator
                + ", " + TS + ", " + TS + ")";
    }

    private static String membership(long id, long group, long user, String role, String guard) {
        return "INSERT INTO group_memberships (id, group_id, user_id, role, status, owner_guard, revision, first_joined_at, "
                + "joined_at) VALUES (" + id + ", " + group + ", " + user + ", '" + role + "', 'ACTIVE', " + guard
                + ", 0, " + TS + ", " + TS + ")";
    }

    private static String expense(long id, long author, String split, long entity, long claimant) {
        return "INSERT INTO group_expenses (id, group_id, author_membership_id, status, revision, amount, transaction_date, "
                + "description, split_method, expense_kind, business_entity_id, claimant_membership_id, created_at, "
                + "updated_at) VALUES (" + id + ", 2, " + author + ", 'POSTED', 0, 10.00, DATE '2024-01-01', 'Taxi', "
                + split + ", 'BUSINESS', " + entity + ", " + claimant + ", " + TS + ", " + TS + ")";
    }

    private static String revision(long expense, long revision, long entity, long claimant) {
        return "INSERT INTO group_expense_revisions (expense_id, group_id, revision, change_kind, status, "
                + "author_membership_id, actor_membership_id, amount, transaction_date, description, split_method, "
                + "expense_kind, business_entity_id, claimant_membership_id, created_at) VALUES (" + expense + ", 2, "
                + revision + ", 'CREATED', 'POSTED', 21, 21, 10.00, DATE '2024-01-01', 'Taxi', NULL, 'BUSINESS', "
                + entity + ", " + claimant + ", " + TS + ")";
    }

    private static String claimPosition(long id, long entity, String employee) {
        return "INSERT INTO group_positions (id, group_id, kind, business_entity_id, employee_membership_id, revision, "
                + "created_at, updated_at) VALUES (" + id + ", 2, 'BUSINESS_CLAIM', " + entity + ", " + employee
                + ", 1, " + TS + ", " + TS + ")";
    }

    private static String event(long id, String debtor, String creditor, long entity) {
        return event(id, "BUSINESS_CLAIM", 0, 1, debtor, creditor, entity);
    }

    private static String event(long id, String type, long expenseRevision, long positionRevision, String debtor,
                                String creditor, long entity) {
        return "INSERT INTO group_financial_events (id, group_id, position_id, position_revision, event_type, expense_id, "
                + "expense_revision, debtor_membership_id, creditor_membership_id, business_entity_id, amount, created_at) "
                + "VALUES (" + id + ", 2, 300, " + positionRevision + ", '" + type + "', 200, " + expenseRevision + ", "
                + debtor + ", " + creditor + ", " + entity + ", 10.00, " + TS + ")";
    }
}
