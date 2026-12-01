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
 * Verifies V12's database-level guarantees behind the service rules. Run against MySQL with
 * -Dpersonal.migration.url/username/password pointing at a disposable empty database; Flyway {@code clean} drops its
 * objects, so never point it at real data.
 */
class GroupMembershipMigrationTests {
    private static final String TS = "TIMESTAMP '2024-01-01 10:00:00'";
    private static final String LATER = "TIMESTAMP '2024-01-08 10:00:00'";
    private static final String HASH = "a".repeat(64);

    @Test
    void enforcesOwnerPendingInvitationLinkAndIdentityConstraints() throws Exception {
        String defaultUrl = "jdbc:h2:mem:group_membership_migration_" + UUID.randomUUID().toString().replace("-", "")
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
            for (int id = 1; id <= 4; id++) {
                sql.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (" + id + ", '+91987654321" + id + "', 'hash', true, 'ACTIVE', " + TS + ", " + TS + ")");
            }
            for (int id = 1; id <= 3; id++) {
                sql.executeUpdate("INSERT INTO group_identities (user_id, username, user_code, group_user_ref, activated_at) "
                        + "VALUES (" + id + ", 'user" + id + "', 'U0123456789ABCDEFGHJKMNPQR" + id + "', "
                        + "'gu_0123456789ABCDEFGHJKMNPQR" + id + "', CURRENT_TIMESTAMP)");
            }
            // User 4 never activated Groups: they cannot create or join a group even by direct SQL.
            assertThatThrownBy(() -> sql.executeUpdate(group(9, 4))).isInstanceOf(SQLException.class);
            sql.executeUpdate(group(1, 1));
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO expense_groups (id, name, group_type, currency, status, "
                    + "revision, created_by_user_id, created_at, updated_at) VALUES (2, 'X', 'PERSONAL', 'INR', 'ACTIVE', 0, 1, "
                    + TS + ", " + TS + ")")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO expense_groups (id, name, group_type, currency, status, "
                    + "revision, created_by_user_id, created_at, updated_at) VALUES (2, 'X', 'SHARED_EXPENSES', 'USD', 'ACTIVE', 0, 1, "
                    + TS + ", " + TS + ")")).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO expense_groups (id, name, group_type, currency, status, "
                    + "revision, created_by_user_id, created_at, updated_at) VALUES (2, 'X', 'SHARED_EXPENSES', 'INR', 'ARCHIVED', 0, 1, "
                    + TS + ", " + TS + ")")).isInstanceOf(SQLException.class);

            sql.executeUpdate(membership(10, 1, 1, "OWNER", "ACTIVE", "1"));
            // One owner per group; a non-owner cannot carry the guard and an owner must hold it.
            assertThatThrownBy(() -> sql.executeUpdate(membership(11, 1, 2, "OWNER", "ACTIVE", "1")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(membership(11, 1, 2, "ADMIN", "ACTIVE", "1")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(membership(11, 1, 2, "OWNER", "ACTIVE", "NULL")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(membership(11, 1, 4, "MEMBER", "ACTIVE", "NULL")))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate(membership(11, 1, 2, "MEMBER", "ACTIVE", "NULL"));
            assertThatThrownBy(() -> sql.executeUpdate(membership(12, 1, 2, "MEMBER", "ACTIVE", "NULL")))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("UPDATE group_memberships SET status = 'LEFT' WHERE id = 11"))
                    .isInstanceOf(SQLException.class);
            sql.executeUpdate("UPDATE group_memberships SET status = 'LEFT', left_at = " + LATER + " WHERE id = 11");

            sql.executeUpdate(invitation(20, 1, 10, 3));
            assertThatThrownBy(() -> sql.executeUpdate(invitation(21, 1, 10, 3))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(invitation(21, 1, 10, 4))).isInstanceOf(SQLException.class);
            sql.executeUpdate("UPDATE group_invitations SET status = 'EXPIRED', pending_guard = NULL, responded_at = "
                    + LATER + " WHERE id = 20");
            sql.executeUpdate(invitation(21, 1, 10, 3));
            assertThatThrownBy(() -> sql.executeUpdate("UPDATE group_invitations SET pending_guard = NULL WHERE id = 21"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("UPDATE group_invitations SET status = 'ACCEPTED' WHERE id = 21"))
                    .isInstanceOf(SQLException.class);

            sql.executeUpdate(link(30, 1, 10, "11111111-1111-1111-1111-111111111111", HASH));
            assertThatThrownBy(() -> sql.executeUpdate(link(31, 1, 10, "22222222-2222-2222-2222-222222222222", HASH)))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(link(31, 1, 10, "11111111-1111-1111-1111-111111111111", "b".repeat(64))))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(link(31, 1, 10, "22222222-2222-2222-2222-222222222222", "B".repeat(64))))
                    .isInstanceOf(SQLException.class);

            // Rows cannot point at a membership of another group.
            sql.executeUpdate(group(2, 2));
            sql.executeUpdate(membership(13, 2, 2, "OWNER", "ACTIVE", "1"));
            assertThatThrownBy(() -> sql.executeUpdate(invitation(22, 2, 10, 3))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_audit_events (group_id, event_type, actor_user_id, "
                    + "subject_membership_id, group_revision, created_at) VALUES (2, 'MEMBER_JOINED', 1, 10, 0, " + TS + ")"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate("INSERT INTO group_audit_events (group_id, event_type, actor_user_id, "
                    + "group_revision, created_at) VALUES (1, 'EXPENSE_DELETED', 1, 0, " + TS + ")"))
                    .isInstanceOf(SQLException.class);

            sql.executeUpdate("INSERT INTO group_identity_rate_limits (user_id, scope, window_started_at, request_count) "
                    + "VALUES (1, 'INVITE_LINK', CURRENT_TIMESTAMP, 1)");
            try (ResultSet result = sql.executeQuery("SELECT COUNT(*) FROM group_memberships")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(3);
            }
        }
    }

    private static String group(long id, long creator) {
        return "INSERT INTO expense_groups (id, name, group_type, currency, status, revision, created_by_user_id, "
                + "created_at, updated_at) VALUES (" + id + ", 'Trip', 'SHARED_EXPENSES', 'INR', 'ACTIVE', 0, " + creator
                + ", " + TS + ", " + TS + ")";
    }

    private static String membership(long id, long group, long user, String role, String status, String guard) {
        return "INSERT INTO group_memberships (id, group_id, user_id, role, status, owner_guard, revision, first_joined_at, "
                + "joined_at) VALUES (" + id + ", " + group + ", " + user + ", '" + role + "', '" + status + "', " + guard
                + ", 0, " + TS + ", " + TS + ")";
    }

    private static String invitation(long id, long group, long inviter, long target) {
        return "INSERT INTO group_invitations (id, group_id, inviter_membership_id, target_user_id, status, pending_guard, "
                + "revision, created_at, expires_at) VALUES (" + id + ", " + group + ", " + inviter + ", " + target
                + ", 'PENDING', 1, 0, " + TS + ", " + LATER + ")";
    }

    private static String link(long id, long group, long creator, String requestId, String hash) {
        return "INSERT INTO group_invite_links (id, group_id, creator_membership_id, client_request_id, code_hash, status, "
                + "revision, created_at, expires_at) VALUES (" + id + ", " + group + ", " + creator + ", '" + requestId
                + "', '" + hash + "', 'ACTIVE', 0, " + TS + ", " + LATER + ")";
    }
}
