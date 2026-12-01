package com.moneymanager.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Run against MySQL with -Dpersonal.migration.url/username/password pointing at a disposable empty database; the
 * test drops and recreates the schema's objects through Flyway {@code clean}, so never point it at real data.
 */
class GroupIdentityMigrationTests {
    private static final String CODE = "U0123456789ABCDEFGHJKMNPQRS";
    private static final String REF = "gu_0123456789ABCDEFGHJKMNPQRS";
    private static final String REF2 = "gu_0123456789ABCDEFGHJKMNPQRT";

    @Test
    void addsIdentityTablesWithoutBackfillingExistingUsersAndBackfillsReferences() throws Exception {
        String defaultUrl = "jdbc:h2:mem:group_identity_migration_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String url = System.getProperty("personal.migration.url", defaultUrl);
        String username = System.getProperty("personal.migration.username", "sa");
        String password = System.getProperty("personal.migration.password", "");
        try (Connection connection = DriverManager.getConnection(url, username, password)) {
            SingleConnectionDataSource source = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            try {
                migrateAndVerify(connection, source);
            } finally {
                Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
            }
        }
    }

    private void migrateAndVerify(Connection connection, SingleConnectionDataSource source) throws Exception {
        {
            Flyway.configure().dataSource(source).target("9").load().migrate();
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("INSERT INTO users (id, mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (1, '+919876543210', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00'), "
                        + "(2, '+919876543211', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00'), "
                        + "(3, '+919876543212', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00'), "
                        + "(4, '+919876543213', 'hash', true, 'ACTIVE', TIMESTAMP '2024-01-01 10:00:00', TIMESTAMP '2024-01-01 10:00:00')");
            }
            Flyway.configure().dataSource(source).target("10").load().migrate();
            try (Statement statement = connection.createStatement()) {
                try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM group_identities")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getInt(1)).isZero();
                }
                // Identities activated before V11 must receive distinct random references.
                statement.executeUpdate(v10Identity(3, "carol", "U0123456789ABCDEFGHJKMNPQ00"));
                statement.executeUpdate(v10Identity(4, "dave", "U0123456789ABCDEFGHJKMNPQ01"));
            }
            Flyway.configure().dataSource(source).load().migrate();
            try (Statement statement = connection.createStatement()) {
                Set<String> backfilled = new HashSet<>();
                try (ResultSet result = statement.executeQuery("SELECT group_user_ref FROM group_identities")) {
                    while (result.next()) {
                        assertThat(result.getString(1)).matches("gu_[0-9A-HJKMNP-TV-Z]{26}");
                        backfilled.add(result.getString(1));
                    }
                }
                assertThat(backfilled).hasSize(2);
                String usedRef = backfilled.iterator().next();

                statement.executeUpdate(identity(1, "alice", CODE, REF));
                // Database uniqueness and grammar are the final defense behind service validation.
                assertThatThrownBy(() -> statement.executeUpdate(identity(2, "alice", "U0123456789ABCDEFGHJKMNPQRT", REF2)))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate(identity(2, "bob", CODE, REF2))).isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate(identity(2, "bob", "U0123456789ABCDEFGHJKMNPQRT", REF)))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate(identity(2, "bob", "U0123456789ABCDEFGHJKMNPQRT", usedRef)))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate(v10Identity(2, "bob", "U0123456789ABCDEFGHJKMNPQRT")))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate(identity(1, "alice2", "U0123456789ABCDEFGHJKMNPQRV", REF2)))
                        .isInstanceOf(SQLException.class);
                for (String badName : new String[] {"Bob", "1bob", "bo", "bob-x"}) {
                    assertThatThrownBy(() -> statement.executeUpdate(identity(2, badName, "U0123456789ABCDEFGHJKMNPQRW", REF2)))
                            .isInstanceOf(SQLException.class);
                }
                for (String badCode : new String[] {"u0123456789ABCDEFGHJKMNPQRW", "U0123456789ABCDEFGHJKMNPQRI",
                        "U0123456789ABCDEFGHJKMNPQRw"}) {
                    assertThatThrownBy(() -> statement.executeUpdate(identity(2, "bob", badCode, REF2))).isInstanceOf(SQLException.class);
                }
                for (String badRef : new String[] {"GU_0123456789ABCDEFGHJKMNPQRW", "gu_0123456789ABCDEFGHJKMNPQRI",
                        "gu_0123456789ABCDEFGHJKMNPQRw", "gu-0123456789ABCDEFGHJKMNPQRW"}) {
                    assertThatThrownBy(() -> statement.executeUpdate(identity(2, "bob", "U0123456789ABCDEFGHJKMNPQRW", badRef)))
                            .isInstanceOf(SQLException.class);
                }
                assertThatThrownBy(() -> statement.executeUpdate(identity(99, "ghost", "U0123456789ABCDEFGHJKMNPQRX", REF2)))
                        .isInstanceOf(SQLException.class);
                statement.executeUpdate(identity(2, "bob", "U0123456789ABCDEFGHJKMNPQRZ", REF2));
                statement.executeUpdate("INSERT INTO group_identity_rate_limits (user_id, scope, window_started_at, request_count) "
                        + "VALUES (1, 'LOOKUP', CURRENT_TIMESTAMP, 1)");
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO group_identity_rate_limits "
                        + "(user_id, scope, window_started_at, request_count) VALUES (1, 'LOOKUP', CURRENT_TIMESTAMP, 1)"))
                        .isInstanceOf(SQLException.class);
                assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO group_identity_rate_limits "
                        + "(user_id, scope, window_started_at, request_count) VALUES (1, 'OTHER', CURRENT_TIMESTAMP, 1)"))
                        .isInstanceOf(SQLException.class);
            }
        }
    }

    private static String v10Identity(long userId, String username, String code) {
        return "INSERT INTO group_identities (user_id, username, user_code, activated_at) VALUES (" + userId + ", '"
                + username + "', '" + code + "', CURRENT_TIMESTAMP)";
    }

    private static String identity(long userId, String username, String code, String ref) {
        return "INSERT INTO group_identities (user_id, username, user_code, group_user_ref, activated_at) VALUES ("
                + userId + ", '" + username + "', '" + code + "', '" + ref + "', CURRENT_TIMESTAMP)";
    }
}
