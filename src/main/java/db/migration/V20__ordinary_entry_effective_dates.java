package db.migration;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class V20__ordinary_entry_effective_dates extends BaseJavaMigration {
    private static final Logger LOG = LoggerFactory.getLogger(V20__ordinary_entry_effective_dates.class);
    private static final int BATCH_SIZE = 500;
    private static final String QUERY = """
            SELECT e.id, e.revision, e.entry_kind, t.revision, t.transaction_date, r.snapshot
            FROM account_entries e
            JOIN financial_transactions t ON t.id = e.transaction_id AND t.user_id = e.user_id
            LEFT JOIN transaction_revisions r ON r.transaction_id = e.transaction_id AND r.user_id = e.user_id
                AND r.revision = CASE WHEN e.entry_kind IN ('CORRECTION_REVERSAL', 'REVERSAL')
                                      THEN e.revision - 1 ELSE e.revision END
            WHERE e.id > ? AND e.effective_date IS NULL
              AND t.type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER',
                             'REPAYMENT_MADE', 'REPAYMENT_RECEIVED')
            ORDER BY e.id LIMIT ?
            """;

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        ObjectMapper mapper = new ObjectMapper();
        long lastId = 0;
        long missing = 0;
        long updated = 0;
        try (PreparedStatement query = connection.prepareStatement(QUERY);
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE account_entries SET effective_date = ? WHERE id = ? AND effective_date IS NULL")) {
            while (true) {
                List<Backfill> batch = new ArrayList<>();
                int count = 0;
                query.setLong(1, lastId);
                query.setInt(2, BATCH_SIZE);
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        count++;
                        lastId = rows.getLong(1);
                        int targetRevision = rows.getInt(2);
                        String kind = rows.getString(3);
                        if ("CORRECTION_REVERSAL".equals(kind) || "REVERSAL".equals(kind)) targetRevision--;
                        LocalDate date = null;
                        if (targetRevision >= 0 && targetRevision == rows.getInt(4)) {
                            date = rows.getDate(5).toLocalDate();
                        } else if (targetRevision >= 0 && targetRevision < rows.getInt(4)) {
                            date = snapshotDate(mapper, rows.getString(6));
                        }
                        if (date == null) missing++;
                        else batch.add(new Backfill(lastId, date));
                    }
                }
                for (Backfill entry : batch) {
                    update.setDate(1, Date.valueOf(entry.date()));
                    update.setLong(2, entry.id());
                    update.addBatch();
                }
                if (!batch.isEmpty()) {
                    update.executeBatch();
                    update.clearBatch();
                    updated += batch.size();
                }
                if (count < BATCH_SIZE) break;
            }
        }
        LOG.info("Backfilled effective dates for {} ordinary ledger entries", updated);
        if (missing > 0) {
            LOG.warn("{} ordinary ledger entries lack a reliable historical date; statements retain the current-date fallback", missing);
        }
    }

    private LocalDate snapshotDate(ObjectMapper mapper, String snapshot) {
        if (snapshot == null) return null;
        try {
            JsonNode root = mapper.readTree(snapshot);
            if (root == null || !root.isObject()) return null;
            JsonNode date = root.path("transactionDate");
            return date.isString() ? LocalDate.parse(date.stringValue()) : null;
        } catch (JacksonException | DateTimeParseException exception) {
            return null;
        }
    }

    private record Backfill(long id, LocalDate date) {}
}
