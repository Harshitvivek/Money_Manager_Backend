package com.moneymanager.group.service;

import java.util.List;
import java.util.Map;

/**
 * Settlement-side port called by {@link SettlementProposalInvalidationListener} whenever a group expense revision changes
 * the obligation basis of positions. {@link GroupSettlementService} (Chunk 14) implements it by moving every PENDING
 * settlement proposal on those positions to INVALIDATED (cause EXPENSE_CHANGED) in the same transaction. Pending
 * compensation proposals are not affected: their basis is the receipt's compensation head, which an expense change never
 * alters. Confirmed receipts and compensations must never be changed. Implementations run after the positions were locked and their revisions advanced, so they may
 * lock proposal rows (positions → proposals) without breaking the documented lock order.
 */
public interface PendingSettlementProposalInvalidator {
    /**
     * @param positionRevisions affected position ID → its revision after this change; ascending by ID, never empty.
     *                          A proposal whose expected position revision is lower is stale.
     * @param cause             CREATED, CORRECTED or REVERSED
     */
    record PositionInvalidation(Long groupId, Long expenseId, long expenseRevision, String cause,
                                Map<Long, Long> positionRevisions) {
        public List<Long> positionIds() {
            return List.copyOf(positionRevisions.keySet());
        }
    }

    /** @return the number of pending proposals invalidated */
    int invalidatePendingProposals(PositionInvalidation invalidation);
}
