package com.moneymanager.group.service;

import com.moneymanager.transaction.dto.TransactionResponses.GroupSource;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class GroupProjectionTransactionReader {
    private final NamedParameterJdbcTemplate jdbc;

    public GroupProjectionTransactionReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<Long, GroupSource> sources(Long userId, Collection<Long> transactionIds) {
        if (transactionIds.isEmpty()) return Map.of();
        return jdbc.query("""
                SELECT p.transaction_id, h.source_kind, h.group_id, h.source_id, r.settlement_id
                FROM personal_group_projection_postings p
                JOIN personal_group_projection_heads h ON h.id=p.projection_head_id AND h.user_id=p.user_id
                LEFT JOIN group_settlement_receipts r
                    ON h.source_kind='SETTLEMENT' AND r.id=h.source_id AND r.group_id=h.group_id
                WHERE p.user_id=:userId AND p.transaction_id IN (:transactionIds)
                """, Map.of("userId", userId, "transactionIds", transactionIds), rs -> {
            Map<Long, GroupSource> result = new LinkedHashMap<>();
            while (rs.next()) {
                Long settlementId = rs.getObject("settlement_id", Long.class);
                result.put(rs.getLong("transaction_id"), new GroupSource(rs.getString("source_kind"),
                        rs.getLong("group_id"), rs.getLong("source_id"), settlementId));
            }
            return result;
        });
    }
}
