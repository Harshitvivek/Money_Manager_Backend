package com.moneymanager.transaction.repository;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class TransactionCategoryHistoryRepository {
    private final JdbcTemplate jdbc;

    public TransactionCategoryHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean existsForCategory(Long userId, Long categoryId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM financial_transaction_categories WHERE user_id = ? AND category_id = ?",
                Integer.class, userId, categoryId);
        return count != null && count > 0;
    }

    public void record(Long userId, Long transactionId, Long categoryId, Instant now) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM financial_transaction_categories WHERE user_id = ? AND transaction_id = ? AND category_id = ?",
                Integer.class, userId, transactionId, categoryId);
        if (count != null && count == 0) {
            jdbc.update("INSERT INTO financial_transaction_categories (user_id, transaction_id, category_id, created_at) VALUES (?, ?, ?, ?)",
                    userId, transactionId, categoryId, Timestamp.from(now));
        }
    }
}