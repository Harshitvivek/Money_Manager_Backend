package com.moneymanager.transaction.repository;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TransactionDependencyRepository {
    private final JdbcTemplate jdbc;

    public TransactionDependencyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(Long userId, Long transactionId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM transaction_dependencies WHERE user_id = ? AND transaction_id = ?",
                Integer.class, userId, transactionId);
        return count != null && count > 0;
    }

    public void record(Long userId, Long transactionId, String type, String referenceKey, Instant now) {
        jdbc.update("INSERT INTO transaction_dependencies (user_id, transaction_id, dependency_type, reference_key, created_at) VALUES (?, ?, ?, ?, ?)",
                userId, transactionId, type, referenceKey, Timestamp.from(now));
    }
}