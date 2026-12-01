package com.moneymanager.group.service;

import java.util.List;

/**
 * Integration hook for every group expense source revision (create, correction, reversal) that appends obligation
 * events. It runs inside the posting transaction after the affected positions were locked and their revisions advanced,
 * so a listener may lock and update rows that depend on those positions (for example, the settlement module invalidates
 * pending proposals on them). A listener failure rolls the whole write back. The production listener is
 * {@link SettlementProposalInvalidationListener}, which forwards to the settlement module's
 * {@link PendingSettlementProposalInvalidator}.
 */
public interface GroupPositionChangeListener {
    /**
     * @param positionIds affected positions, ascending; never empty
     * @param cause the revision's change kind: CREATED, CORRECTED or REVERSED
     */
    record PositionChange(Long groupId, Long expenseId, long expenseRevision, String cause, List<Long> positionIds) {}

    void onPositionsChanged(PositionChange change);
}
