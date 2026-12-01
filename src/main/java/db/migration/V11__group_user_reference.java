package db.migration;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Adds the opaque Groups user reference ({@code gu_} plus 26 Crockford-base32 characters from 128 SecureRandom
 * bits). Any identities activated before this migration are backfilled with fresh random values; SQL has no
 * portable random generator across MySQL and H2, so this migration is Java. Self-contained on purpose: it must not
 * change when application code changes.
 */
public class V11__group_user_reference extends BaseJavaMigration {
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE group_identities ADD COLUMN group_user_ref CHAR(29) NULL");
            List<Long> userIds = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery("SELECT user_id FROM group_identities ORDER BY user_id")) {
                while (rows.next()) userIds.add(rows.getLong(1));
            }
            SecureRandom random = new SecureRandom();
            Set<String> used = new HashSet<>();
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE group_identities SET group_user_ref = ? WHERE user_id = ?")) {
                for (Long userId : userIds) {
                    String ref;
                    do ref = next(random); while (!used.add(ref));
                    update.setString(1, ref);
                    update.setLong(2, userId);
                    update.executeUpdate();
                }
            }
            statement.execute("ALTER TABLE group_identities MODIFY group_user_ref CHAR(29) NOT NULL");
            statement.execute("ALTER TABLE group_identities ADD CONSTRAINT uk_group_identity_user_ref UNIQUE (group_user_ref)");
            statement.execute("ALTER TABLE group_identities ADD CONSTRAINT chk_group_identity_user_ref "
                    + "CHECK (REGEXP_LIKE(group_user_ref, '^gu_[0-9A-HJKMNP-TV-Z]{26}$', 'c'))");
        }
    }

    private static String next(SecureRandom random) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        BigInteger value = new BigInteger(1, bytes);
        char[] digits = new char[26];
        for (int index = digits.length - 1; index >= 0; index--) {
            digits[index] = ALPHABET.charAt(value.and(BigInteger.valueOf(31)).intValue());
            value = value.shiftRight(5);
        }
        return "gu_" + new String(digits);
    }
}
